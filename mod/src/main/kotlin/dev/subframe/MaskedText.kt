@file:OptIn(ExperimentalOneConfigUiApi::class)

package dev.subframe

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.polyfrost.oneconfig.api.config.v1.Property
import org.polyfrost.oneconfig.api.config.v1.Visualizer
import org.polyfrost.oneconfig.api.ui.v1.ExperimentalOneConfigUiApi
import org.polyfrost.oneconfig.api.ui.v1.components.TextField

/**
 * A text row whose value is drawn as dots: the OBS password, so it can't be read off a stream. OneConfig's @Text has
 * no such mode, but its TextField does. Typing sets the property, which runs the page's save callback.
 */
internal object MaskedText {
    @JvmField
    val visualizer: Visualizer = Visualizer { prop: Property<*> -> Field(prop) }

    @Composable
    private fun Field(prop: Property<*>) {
        var value by remember(prop) { mutableStateOf(prop.get() as? String ?: "") }
        TextField(
            value = value,
            onValueChange = {
                value = it
                prop.setAs<String>(it)
            },
            modifier = Modifier.width(200.dp),
            placeholder = "From OBS", // empty: Aurender reads OBS's own websocket login
            masked = true,
        )
    }
}
