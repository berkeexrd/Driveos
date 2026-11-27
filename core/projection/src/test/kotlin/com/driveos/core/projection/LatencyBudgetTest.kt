package com.driveos.core.projection

import com.driveos.core.model.ProjectionTransport
import com.driveos.core.projection.abr.LatencyBudgetModel
import com.driveos.core.projection.abr.LatencyInputs
import com.driveos.core.projection.abr.LatencyStage
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LatencyBudgetTest {

    @Test
    fun usb60FpsMeets80MsTargetWithDefaultEstimates() {
        val est = LatencyBudgetModel.estimate(
            LatencyInputs(
                transport = ProjectionTransport.USB_AOA,
                sourceFps = 60,
                receiverRefreshHz = 60f,
            ),
        )
        // Render 16.67 + Encode 8 + USB 2 + Decode 12 + Display 25 = 63.67 ms
        assertThat(est.withinTarget).isTrue()
        assertThat(est.totalMs).isWithin(0.5).of(63.67)
        assertThat(est.dominant).isEqualTo(LatencyStage.DISPLAY)
        assertThat(est.measuredShare).isEqualTo(0.0)
    }

    @Test
    fun measuredInputsOverrideDefaultsAndDetectBudgetOverrun() {
        val est = LatencyBudgetModel.estimate(
            LatencyInputs(
                transport = ProjectionTransport.TCP_WIFI,
                sourceFps = 30,
                receiverRefreshHz = 60f,
                captureToArrivalMs = 30.0,
                sourceEncodeMs = 10.0,
                decodeMs = 18.0,
            ),
        )
        assertThat(est.ms(LatencyStage.ENCODE)).isEqualTo(10.0)
        assertThat(est.ms(LatencyStage.TRANSPORT)).isEqualTo(20.0) // 30 - 10
        assertThat(est.ms(LatencyStage.DECODE)).isEqualTo(18.0)
        // 33.33 + 10 + 20 + 18 + 25 = 106.33 ms > 80 ms
        assertThat(est.withinTarget).isFalse()
        assertThat(est.measuredShare).isGreaterThan(0.4)
    }
}
