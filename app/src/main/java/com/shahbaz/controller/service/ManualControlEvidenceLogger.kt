package com.shahbaz.controller.service

import android.content.Context
import com.shahbaz.controller.mavlink.TimesyncEstimator
import java.io.BufferedWriter
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets

/**
 * Stores raw Android TX evidence for the later 50 m/latency test.
 * It intentionally records blank offset/uncertainty until TIMESYNC has a
 * usable estimate; the analyzer will not count such packets as successful.
 */
class ManualControlEvidenceLogger(
    context: Context,
    private val phoneId: String,
) : Closeable {
    private val outputFile = File(context.applicationContext.filesDir, FILE_NAME)
    private val writer: BufferedWriter

    init {
        require(phoneId.matches(Regex("[A-Za-z0-9_-]{1,16}"))) {
            "phoneId must be a short alphanumeric label such as A or B"
        }
        writer = BufferedWriter(
            OutputStreamWriter(FileOutputStream(outputFile, false), StandardCharsets.UTF_8),
        )
        writer.append(HEADER).append('\n')
        writer.flush()
    }

    @Synchronized
    fun record(
        probeId: Long,
        appTxUs: Long,
        estimate: TimesyncEstimator.Estimate?,
    ) {
        check(probeId >= 0L && appTxUs >= 0L)
        val clock = clockFieldsForTx(estimate, appTxUs)
        writer.append(
            formatRow(
                phoneId = phoneId,
                probeId = probeId,
                appTxUs = appTxUs,
                offsetUs = clock.first,
                uncertaintyUs = clock.second,
            ),
        ).append('\n')
        writer.flush()
    }

    fun file(): File = outputFile

    @Synchronized
    override fun close() {
        writer.close()
    }

    companion object {
        const val FILE_NAME = "t9_2_app_tx.csv"
        private const val HEADER =
            "phone_id,probe_id,app_tx_us,fc_minus_app_offset_us,clock_uncertainty_us"

        fun clockFieldsForTx(
            estimate: TimesyncEstimator.Estimate?,
            appTxUs: Long,
        ): Pair<Long?, Long?> {
            if (estimate == null || appTxUs < 0L ||
                estimate.sampleTimeNs < 0L ||
                appTxUs > Long.MAX_VALUE / 1000L) {
                return null to null
            }
            val appTxNs = appTxUs * 1000L
            if (estimate.sampleTimeNs > appTxNs ||
                appTxNs - estimate.sampleTimeNs > MAX_TIMESYNC_AGE_NS) {
                return null to null
            }
            return estimate.fcMinusAppOffsetUs to estimate.clockUncertaintyUs
        }

        fun formatRow(
            phoneId: String,
            probeId: Long,
            appTxUs: Long,
            offsetUs: Long?,
            uncertaintyUs: Long?,
        ): String = listOf(
            phoneId,
            probeId.toString(),
            appTxUs.toString(),
            offsetUs?.toString().orEmpty(),
            uncertaintyUs?.toString().orEmpty(),
        ).joinToString(",")

        private const val MAX_TIMESYNC_AGE_NS = 3_000_000_000L
    }
}
