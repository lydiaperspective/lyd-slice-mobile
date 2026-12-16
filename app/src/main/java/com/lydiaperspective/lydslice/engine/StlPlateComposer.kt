package com.lydiaperspective.lydslice.engine

import android.content.Context
import android.net.Uri
import com.lydiaperspective.lydslice.data.ModelPlacement
import com.lydiaperspective.lydslice.data.PrinterProfile
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Combines multiple STL meshes into one binary STL for the native slicer.
 * Placement xMm/yMm represent each model's XY centre in printer coordinates.
 */
object StlPlateComposer {
    private const val MAX_TRIANGLES = 500_000
    private const val SPACING_MM = 3.0
    private const val EDGE_MARGIN_MM = 5.0
    private const val BED_ROTATION_STEP_DEGREES = 5

    private data class Mesh(val vertices: FloatArray, val bounds: Bounds)
    private data class Bounds(val minX: Double, val minY: Double, val minZ: Double,
                              val maxX: Double, val maxY: Double, val maxZ: Double) {
        val width get() = maxX - minX
        val depth get() = maxY - minY
        val height get() = maxZ - minZ
    }
    private data class Orientation(val x: Float, val y: Float, val bounds: Bounds, val contactArea: Double)

    fun arrange(context: Context, models: List<ModelPlacement>, printer: PrinterProfile): List<ModelPlacement> {
        require(models.isNotEmpty()) { "Import at least one STL model before arranging." }
        require(printer.buildPlateShape.equals("Rectangular", true)) {
            "Automatic arrangement currently supports rectangular build plates only."
        }
        val bedW = printer.bedWidthMm.toDouble()
        val bedD = printer.bedDepthMm.toDouble()
        require(bedW > EDGE_MARGIN_MM * 2 && bedD > EDGE_MARGIN_MM * 2) {
            "The configured build plate is smaller than the required safety margins."
        }
        val meshes = models.map { readMesh(openModel(context, it)) }
        // Pack exclusively in lower-left-origin physical bed coordinates. Convert to the
        // printer's configured origin only once, after the complete layout is validated.
        data class Packed(val index: Int, val pose: Orientation, val rotationZ: Float, val bounds: Bounds, var centerX: Double = 0.0, var centerY: Double = 0.0)
        val oriented = models.indices.map { index ->
            val pose = chooseOrientation(meshes[index])
            val bedPose = chooseBedRotation(meshes[index], pose, bedW, bedD, models[index].displayName)
            Packed(index, pose, bedPose.first, bedPose.second)
        }.sortedByDescending { it.bounds.width * it.bounds.depth }

        val usableW = bedW - EDGE_MARGIN_MM * 2.0
        val usableD = bedD - EDGE_MARGIN_MM * 2.0
        var cursorX = EDGE_MARGIN_MM
        var cursorY = EDGE_MARGIN_MM
        var rowDepth = 0.0
        var minPackedX = Double.POSITIVE_INFINITY
        var minPackedY = Double.POSITIVE_INFINITY
        var maxPackedX = Double.NEGATIVE_INFINITY
        var maxPackedY = Double.NEGATIVE_INFINITY

        for (item in oriented) {
            val w = item.bounds.width
            val d = item.bounds.depth
            require(w <= usableW + 1e-6 && d <= usableD + 1e-6) {
                "${models[item.index].displayName} does not fit inside the safe build area (${"%.1f".format(w)} × ${"%.1f".format(d)} mm; available ${"%.1f".format(usableW)} × ${"%.1f".format(usableD)} mm)."
            }
            if (cursorX + w > bedW - EDGE_MARGIN_MM + 1e-6) {
                cursorX = EDGE_MARGIN_MM
                cursorY += rowDepth + SPACING_MM
                rowDepth = 0.0
            }
            require(cursorY + d <= bedD - EDGE_MARGIN_MM + 1e-6) {
                "The models do not all fit on the configured build plate with a ${EDGE_MARGIN_MM.toInt()} mm safety margin. Remove a model, reduce its size, or use a larger printer profile."
            }
            item.centerX = cursorX + w / 2.0
            item.centerY = cursorY + d / 2.0
            minPackedX = min(minPackedX, cursorX)
            minPackedY = min(minPackedY, cursorY)
            maxPackedX = max(maxPackedX, cursorX + w)
            maxPackedY = max(maxPackedY, cursorY + d)
            cursorX += w + SPACING_MM
            rowDepth = max(rowDepth, d)
        }

        // Centre the packed group within the safe area, not the nominal bed edge.
        val safeCenterX = bedW / 2.0
        val safeCenterY = bedD / 2.0
        val shiftX = safeCenterX - (minPackedX + maxPackedX) / 2.0
        val shiftY = safeCenterY - (minPackedY + maxPackedY) / 2.0
        val originX = if (printer.originAtCenter) bedW / 2.0 else 0.0
        val originY = if (printer.originAtCenter) bedD / 2.0 else 0.0

        val result = oriented.map { item ->
            val centerX = item.centerX + shiftX
            val centerY = item.centerY + shiftY
            val model = models[item.index].copy(
                xMm = (centerX - originX).toFloat(),
                yMm = (centerY - originY).toFloat(),
                zMm = 0f,
                rotationXDegrees = item.pose.x,
                rotationYDegrees = item.pose.y,
                rotationZDegrees = item.rotationZ,
                sizeXmm = item.bounds.width.toFloat(),
                sizeYmm = item.bounds.depth.toFloat(),
                sizeZmm = item.bounds.height.toFloat()
            )
            // Validate the actual transformed mesh vertices using the same transform as
            // plate composition; bounding-box estimates alone must never place it off-bed.
            validatePlacement(meshes[item.index], model, printer)
            model
        }
        return result
    }

    /** Re-orient a model onto its broadest detected flat face and put its lowest point on Z=0. */
    fun levelToBuildPlate(context: Context, model: ModelPlacement): ModelPlacement {
        val mesh = readMesh(openModel(context, model))
        val pose = chooseOrientation(mesh)
        return model.copy(rotationXDegrees = pose.x, rotationYDegrees = pose.y, zMm = 0f,
            sizeXmm = pose.bounds.width.toFloat(), sizeYmm = pose.bounds.depth.toFloat(),
            sizeZmm = pose.bounds.height.toFloat())
    }

    private fun validatePlacement(mesh: Mesh, placement: ModelPlacement, printer: PrinterProfile) {
        val minX = if (printer.originAtCenter) -printer.bedWidthMm / 2.0 else 0.0
        val minY = if (printer.originAtCenter) -printer.bedDepthMm / 2.0 else 0.0
        val maxX = minX + printer.bedWidthMm
        val maxY = minY + printer.bedDepthMm
        val cx = (mesh.bounds.minX + mesh.bounds.maxX) / 2.0
        val cy = (mesh.bounds.minY + mesh.bounds.maxY) / 2.0
        val cz = (mesh.bounds.minZ + mesh.bounds.maxZ) / 2.0
        val rotatedMinZ = transformedBounds(mesh, placement.rotationXDegrees,
            placement.rotationYDegrees, placement.rotationZDegrees).minZ
        var lowZ = Double.POSITIVE_INFINITY
        var highZ = Double.NEGATIVE_INFINITY
        for (i in mesh.vertices.indices step 3) {
            val p = rotate(mesh.vertices[i].toDouble() - cx, mesh.vertices[i + 1].toDouble() - cy,
                mesh.vertices[i + 2].toDouble() - cz, placement.rotationXDegrees,
                placement.rotationYDegrees, placement.rotationZDegrees)
            val x = placement.xMm + p[0]
            val y = placement.yMm + p[1]
            val z = p[2] - rotatedMinZ + placement.zMm
            require(x >= minX - 0.01 && x <= maxX + 0.01 && y >= minY - 0.01 && y <= maxY + 0.01) {
                "Auto arrange produced an out-of-bounds placement for '${placement.displayName}'. The layout was not applied."
            }
            lowZ = min(lowZ, z); highZ = max(highZ, z)
        }
        require(lowZ >= -0.01 && highZ <= printer.buildHeightMm + 0.01) {
            "Auto arrange placed '${placement.displayName}' outside the build height. The layout was not applied."
        }
    }

    fun compose(
        context: Context,
        models: List<ModelPlacement>,
        printer: PrinterProfile,
        destination: File
    ): File {
        require(models.isNotEmpty()) { "No models were supplied for plate composition." }
        require(models.size <= 100) { "A single plate is limited to 100 imported models." }
        var totalTriangles = 0
        val all = models.map { model ->
            val mesh = readMesh(openModel(context, model))
            totalTriangles += mesh.vertices.size / 9
            require(totalTriangles <= MAX_TRIANGLES) {
                "The combined plate exceeds the supported triangle limit of $MAX_TRIANGLES."
            }
            model to mesh
        }
        require(totalTriangles > 0) { "The combined plate contains no triangles." }
        val plateMinX = if (printer.originAtCenter) -printer.bedWidthMm / 2.0 else 0.0
        val plateMinY = if (printer.originAtCenter) -printer.bedDepthMm / 2.0 else 0.0
        val plateMaxX = plateMinX + printer.bedWidthMm
        val plateMaxY = plateMinY + printer.bedDepthMm
        val plateMinZ = 0.0
        val output = ByteBuffer.allocate(84 + totalTriangles * 50).order(ByteOrder.LITTLE_ENDIAN)
        val header = "Lyd Slice multi-model plate".toByteArray(Charsets.US_ASCII)
        output.put(header.copyOf(80))
        output.putInt(totalTriangles)
        for ((placement, mesh) in all) {
            val sourceCenterX = (mesh.bounds.minX + mesh.bounds.maxX) / 2.0
            val sourceCenterY = (mesh.bounds.minY + mesh.bounds.maxY) / 2.0
            val sourceCenterZ = (mesh.bounds.minZ + mesh.bounds.maxZ) / 2.0
            val orientedBounds = transformedBounds(mesh, placement.rotationXDegrees, placement.rotationYDegrees)
            val rotatedMinZ = orientedBounds.minZ
            for (offset in mesh.vertices.indices step 9) {
                val transformed = DoubleArray(9)
                var minZ = Double.POSITIVE_INFINITY
                var maxZ = Double.NEGATIVE_INFINITY
                for (vertex in 0 until 3) {
                    val local = rotate(
                        mesh.vertices[offset + vertex * 3].toDouble() - sourceCenterX,
                        mesh.vertices[offset + vertex * 3 + 1].toDouble() - sourceCenterY,
                        mesh.vertices[offset + vertex * 3 + 2].toDouble() - sourceCenterZ,
                        placement.rotationXDegrees, placement.rotationYDegrees, placement.rotationZDegrees
                    )
                    val x = local[0]
                    val y = local[1]
                    val z = local[2] - rotatedMinZ + placement.zMm
                    transformed[vertex * 3] = placement.xMm + x
                    transformed[vertex * 3 + 1] = placement.yMm + y
                    transformed[vertex * 3 + 2] = z
                    minZ = min(minZ, z)
                    maxZ = max(maxZ, z)
                }
                var insideXY = true
                for (vertex in 0 until 3) {
                    val x = transformed[vertex * 3]
                    val y = transformed[vertex * 3 + 1]
                    if (x < plateMinX - 0.01 || x > plateMaxX + 0.01 ||
                        y < plateMinY - 0.01 || y > plateMaxY + 0.01) insideXY = false
                }
                require(insideXY && minZ >= plateMinZ - 0.01 &&
                    maxZ <= printer.buildHeightMm + 0.01) {
                    "Model '${placement.displayName}' is outside the configured build volume. Use Auto arrange or adjust its placement."
                }
                val ax = transformed[3] - transformed[0]
                val ay = transformed[4] - transformed[1]
                val az = transformed[5] - transformed[2]
                val bx = transformed[6] - transformed[0]
                val by = transformed[7] - transformed[1]
                val bz = transformed[8] - transformed[2]
                var nx = ay * bz - az * by
                var ny = az * bx - ax * bz
                var nz = ax * by - ay * bx
                val length = kotlin.math.sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-12)
                nx /= length; ny /= length; nz /= length
                output.putFloat(nx.toFloat()).putFloat(ny.toFloat()).putFloat(nz.toFloat())
                transformed.forEach { output.putFloat(it.toFloat()) }
                output.putShort(0)
            }
        }
        destination.parentFile?.mkdirs()
        destination.writeBytes(output.array())
        return destination
    }

    private fun chooseBedRotation(
        mesh: Mesh,
        pose: Orientation,
        bedW: Double,
        bedD: Double,
        modelName: String
    ): Pair<Float, Bounds> {
        val candidates = (0..(90 / BED_ROTATION_STEP_DEGREES)).map { it * BED_ROTATION_STEP_DEGREES }
            .map { degrees ->
                val rotation = degrees.toFloat()
                rotation to transformedBounds(mesh, pose.x, pose.y, rotation)
            }
            .filter { (_, bounds) ->
                bounds.width <= bedW - EDGE_MARGIN_MM * 2.0 &&
                    bounds.depth <= bedD - EDGE_MARGIN_MM * 2.0
            }
        return candidates.maxWithOrNull(
            compareBy<Pair<Float, Bounds>> {
                min((bedW - it.second.width) / 2.0, (bedD - it.second.depth) / 2.0)
            }.thenBy { -kotlin.math.abs(it.first) }
        ) ?: run {
            val unrotated = transformedBounds(mesh, pose.x, pose.y)
            error(
                "$modelName is too large for the configured build plate, even after trying diagonal rotations. " +
                    "Model footprint: ${"%.1f".format(unrotated.width)} × ${"%.1f".format(unrotated.depth)} mm; " +
                    "usable bed with edge margins: ${"%.1f".format(bedW - EDGE_MARGIN_MM * 2)} × ${"%.1f".format(bedD - EDGE_MARGIN_MM * 2)} mm. " +
                    "Reduce the model size or verify the printer's usable bed dimensions."
            )
        }
    }

    /**
     * Tests six axis-aligned bed-facing orientations. It prefers the largest flat
     * contact face, then lower height and a smaller footprint. This is a geometric
     * heuristic, not a full support-generation or print-time simulation.
     */
    private fun chooseOrientation(mesh: Mesh): Orientation {
        val candidates = listOf(0f to 0f, 180f to 0f, 90f to 0f, -90f to 0f, 0f to 90f, 0f to -90f)
            .map { (rx, ry) ->
                val bounds = transformedBounds(mesh, rx, ry)
                var contact = 0.0
                val cx = (mesh.bounds.minX + mesh.bounds.maxX) / 2.0
                val cy = (mesh.bounds.minY + mesh.bounds.maxY) / 2.0
                val cz = (mesh.bounds.minZ + mesh.bounds.maxZ) / 2.0
                val triangleCount = mesh.vertices.size / 9
                val sampleStride = max(1, triangleCount / 50_000)
                for (offset in 0 until mesh.vertices.size step (9 * sampleStride)) {
                    val p = (0..2).map { vertex ->
                        rotate(mesh.vertices[offset + vertex * 3].toDouble() - cx,
                            mesh.vertices[offset + vertex * 3 + 1].toDouble() - cy,
                            mesh.vertices[offset + vertex * 3 + 2].toDouble() - cz, rx, ry, 0f)
                    }
                    val ax = p[1][0] - p[0][0]; val ay = p[1][1] - p[0][1]; val az = p[1][2] - p[0][2]
                    val bx = p[2][0] - p[0][0]; val by = p[2][1] - p[0][1]; val bz = p[2][2] - p[0][2]
                    val nx = ay * bz - az * by; val ny = az * bx - ax * bz; val nz = ax * by - ay * bx
                    val twiceArea = sqrt(nx * nx + ny * ny + nz * nz)
                    if (p.all { it[2] <= bounds.minZ + 0.05 } && twiceArea > 1e-9 &&
                        kotlin.math.abs(nz) >= twiceArea * 0.995) contact += (twiceArea / 2.0) * sampleStride
                }
                Orientation(rx, ry, bounds, contact)
            }
        return candidates.maxWithOrNull(
            compareBy<Orientation> { it.contactArea }
                .thenBy { -it.bounds.height }
                .thenBy { -(it.bounds.width * it.bounds.depth) }
        ) ?: Orientation(0f, 0f, mesh.bounds, 0.0)
    }

    private fun transformedBounds(mesh: Mesh, rx: Float, ry: Float, rz: Float = 0f): Bounds {
        val cx = (mesh.bounds.minX + mesh.bounds.maxX) / 2.0
        val cy = (mesh.bounds.minY + mesh.bounds.maxY) / 2.0
        val cz = (mesh.bounds.minZ + mesh.bounds.maxZ) / 2.0
        var minX = Double.POSITIVE_INFINITY; var minY = minX; var minZ = minX
        var maxX = Double.NEGATIVE_INFINITY; var maxY = maxX; var maxZ = maxX
        for (i in mesh.vertices.indices step 3) {
            val p = rotate(mesh.vertices[i].toDouble() - cx, mesh.vertices[i + 1].toDouble() - cy,
                mesh.vertices[i + 2].toDouble() - cz, rx, ry, rz)
            minX = min(minX, p[0]); maxX = max(maxX, p[0])
            minY = min(minY, p[1]); maxY = max(maxY, p[1])
            minZ = min(minZ, p[2]); maxZ = max(maxZ, p[2])
        }
        return Bounds(minX, minY, minZ, maxX, maxY, maxZ)
    }

    private fun rotate(x: Double, y: Double, z: Double, rx: Float, ry: Float, rz: Float): DoubleArray {
        val ax = rx * PI / 180.0; val ay = ry * PI / 180.0; val az = rz * PI / 180.0
        val x1 = x
        val y1 = y * cos(ax) - z * sin(ax)
        val z1 = y * sin(ax) + z * cos(ax)
        val x2 = x1 * cos(ay) + z1 * sin(ay)
        val y2 = y1
        val z2 = -x1 * sin(ay) + z1 * cos(ay)
        return doubleArrayOf(x2 * cos(az) - y2 * sin(az), x2 * sin(az) + y2 * cos(az), z2)
    }

    private fun openModel(context: Context, model: ModelPlacement): File {
        val uri = Uri.parse(model.uri)
        return when (uri.scheme) {
            "file" -> File(uri.path ?: error("Invalid model path"))
            "content" -> {
                val temp = File(context.cacheDir, "plate-${model.id}.stl")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    temp.outputStream().use { output -> input.copyTo(output) }
                } ?: error("Cannot open ${model.displayName}")
                temp
            }
            else -> error("Unsupported STL location for ${model.displayName}")
        }.also { require(it.isFile && it.length() >= 84L) { "${model.displayName} is not a valid STL file." } }
    }

    private fun readMesh(file: File): Mesh {
        require(file.length() <= 64L * 1024L * 1024L) { "STL file is larger than the 64 MB safety limit." }
        RandomAccessFile(file, "r").use { input ->
            val header = ByteArray(84)
            input.readFully(header)
            val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            buffer.position(80)
            val count = buffer.int
            val expected = 84L + count.toLong() * 50L
            if (count > 0 && expected == file.length()) {
                require(count <= MAX_TRIANGLES) { "STL contains too many triangles." }
                val vertices = FloatArray(count * 9)
                val record = ByteArray(50)
                var minX = Double.POSITIVE_INFINITY; var minY = minX; var minZ = minX
                var maxX = Double.NEGATIVE_INFINITY; var maxY = maxX; var maxZ = maxX
                var target = 0
                repeat(count) {
                    input.readFully(record)
                    val tri = ByteBuffer.wrap(record).order(ByteOrder.LITTLE_ENDIAN)
                    tri.position(12)
                    repeat(3) {
                        val x = tri.float; val y = tri.float; val z = tri.float
                        require(x.isFinite() && y.isFinite() && z.isFinite()) {
                            "STL contains non-finite vertex coordinates."
                        }
                        vertices[target++] = x; vertices[target++] = y; vertices[target++] = z
                        minX = min(minX, x.toDouble()); minY = min(minY, y.toDouble()); minZ = min(minZ, z.toDouble())
                        maxX = max(maxX, x.toDouble()); maxY = max(maxY, y.toDouble()); maxZ = max(maxZ, z.toDouble())
                    }
                }
                require(maxX > minX && maxY > minY && maxZ > minZ) {
                    "STL has no measurable 3D volume."
                }
                return Mesh(vertices, Bounds(minX, minY, minZ, maxX, maxY, maxZ))
            }
        }
        val text = file.readText(Charsets.US_ASCII)
        val vertexPattern = Regex("""(?i)vertex\s+([-+0-9.eE]+)\s+([-+0-9.eE]+)\s+([-+0-9.eE]+)""")
        val matches = vertexPattern.findAll(text).toList()
        require(matches.isNotEmpty() && matches.size % 3 == 0) { "STL is neither a valid binary nor ASCII mesh." }
        require(matches.size / 3 <= MAX_TRIANGLES) { "STL contains too many triangles." }
        val vertices = FloatArray(matches.size * 3)
        var minX = Double.POSITIVE_INFINITY; var minY = minX; var minZ = minX
        var maxX = Double.NEGATIVE_INFINITY; var maxY = maxX; var maxZ = maxX
        matches.forEachIndexed { index, match ->
            val x = match.groupValues[1].toFloat(); val y = match.groupValues[2].toFloat(); val z = match.groupValues[3].toFloat()
            require(x.isFinite() && y.isFinite() && z.isFinite()) { "STL contains non-finite vertex coordinates." }
            vertices[index * 3] = x; vertices[index * 3 + 1] = y; vertices[index * 3 + 2] = z
            minX = min(minX, x.toDouble()); minY = min(minY, y.toDouble()); minZ = min(minZ, z.toDouble())
            maxX = max(maxX, x.toDouble()); maxY = max(maxY, y.toDouble()); maxZ = max(maxZ, z.toDouble())
        }
        require(maxX > minX && maxY > minY && maxZ > minZ) { "STL has no measurable 3D volume." }
        return Mesh(vertices, Bounds(minX, minY, minZ, maxX, maxY, maxZ))
    }
}
