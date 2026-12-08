package de.schlauch.protokoll

class Diarizer {
    private val lock = Any()
    private var noiseFloor = 400.0
    private var lastSpeaker = 1
    private val pitches = FloatArray(4096)
    private var pitchCount = 0
    private val centers = DoubleArray(3)
    private val weights = IntArray(3)
    private var centerCount = 0

    fun reset() {
        synchronized(lock) {
            noiseFloor = 400.0
            lastSpeaker = 1
            pitchCount = 0
        }
    }

    fun resetAll() {
        synchronized(lock) {
            noiseFloor = 400.0
            lastSpeaker = 1
            pitchCount = 0
            centerCount = 0
            for (i in 0 until 3) {
                centers[i] = 0.0
                weights[i] = 0
            }
        }
    }

    fun consume(data: ShortArray, len: Int) {
        synchronized(lock) {
            var i = 0
            while (i + 320 <= len) {
                var sum = 0.0
                for (j in i until i + 320) {
                    sum += data[j].toDouble()
                }
                val mean = sum / 320.0

                var energy = 0.0
                for (j in i until i + 320) {
                    val diff = data[j].toDouble() - mean
                    energy += diff * diff
                }
                val rms = kotlin.math.sqrt(energy / 320.0)
                noiseFloor = if (rms < noiseFloor) {
                    0.9 * noiseFloor + 0.1 * rms
                } else {
                    noiseFloor * 1.0005 + 0.05
                }

                val floorScaled = noiseFloor * 4.0
                val threshold = if (floorScaled > 200.0) floorScaled else 200.0
                if (rms > threshold && energy >= 1.0) {
                    var bestNorm = 0.0
                    var bestLag = 0
                    var lag = 40
                    while (lag <= 266) {
                        var corr = 0.0
                        val end = i + 320 - lag
                        for (j in i until end) {
                            corr += (data[j].toDouble() - mean) * (data[j + lag].toDouble() - mean)
                        }
                        val norm = corr / energy
                        if (norm > bestNorm) {
                            bestNorm = norm
                            bestLag = lag
                        }
                        lag++
                    }
                    if (bestNorm >= 0.45 && bestLag > 0 && pitchCount < pitches.size) {
                        pitches[pitchCount] = (16000.0 / bestLag.toDouble()).toFloat()
                        pitchCount++
                    }
                }
                i += 320
            }
        }
    }

    fun snapshot(): Int {
        synchronized(lock) {
            if (pitchCount < 4) {
                pitchCount = 0
                return lastSpeaker
            }
            val sorted = pitches.copyOf(pitchCount)
            sorted.sort()
            val median = sorted[sorted.size / 2].toDouble()
            pitchCount = 0

            if (centerCount == 0) {
                centers[0] = median
                weights[0] = 1
                centerCount = 1
                lastSpeaker = 1
                return 1
            }

            var bestIdx = 0
            var bestDiff = kotlin.math.abs(centers[0] - median)
            for (k in 1 until centerCount) {
                val diff = kotlin.math.abs(centers[k] - median)
                if (diff < bestDiff) {
                    bestDiff = diff
                    bestIdx = k
                }
            }

            if (bestDiff <= 30.0 || centerCount >= 3) {
                val w = weights[bestIdx].toDouble()
                centers[bestIdx] = (centers[bestIdx] * w + median) / (w + 1.0)
                weights[bestIdx] = weights[bestIdx] + 1
                lastSpeaker = bestIdx + 1
                return bestIdx + 1
            }

            val idx = centerCount
            centers[idx] = median
            weights[idx] = 1
            centerCount++
            lastSpeaker = idx + 1
            return idx + 1
        }
    }
}
