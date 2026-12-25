package com.watchbridge.wear

import android.content.Context
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material.Button
import androidx.wear.protolayout.material.ButtonColors
import androidx.wear.protolayout.material.Text
import androidx.wear.protolayout.material.Typography
import androidx.wear.protolayout.material.layouts.PrimaryLayout
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Now Playing" tile: shows what's playing on the iPhone (via the Apple Media Service)
 * with previous / play-pause / next buttons. Tapping the track info opens the app.
 */
class MusicTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onTileRequest(req: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> =
        scope.future {
            val before = BridgeState.status.value.media
            val command = when (req.currentState.lastClickableId) {
                ID_PREV -> MediaControl.PREVIOUS
                ID_TOGGLE -> MediaControl.TOGGLE
                ID_NEXT -> MediaControl.NEXT
                ID_VOL_DOWN -> MediaControl.VOLUME_DOWN
                ID_VOL_UP -> MediaControl.VOLUME_UP
                else -> null
            }
            if (command != null) {
                MediaControl.send(command)
                // Wait briefly for the iPhone to report the change, so the tile shows the new state.
                withTimeoutOrNull(1200) {
                    BridgeState.status.first { s ->
                        s.media.playing != before.playing || s.media.title != before.title ||
                            s.media.volume != before.volume
                    }
                }
            }
            val s = BridgeState.status.value
            TileBuilders.Tile.Builder()
                .setResourcesVersion(RES_VERSION)
                .setFreshnessIntervalMillis(0)
                .setTileTimeline(
                    TimelineBuilders.Timeline.fromLayoutElement(layout(this@MusicTileService, req.deviceConfiguration, s))
                )
                .build()
        }

    override fun onTileResourcesRequest(req: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> {
        val b = ResourceBuilders.Resources.Builder().setVersion(RES_VERSION)
        mapOf(
            IC_PLAY to R.drawable.ic_tile_play, IC_PAUSE to R.drawable.ic_tile_pause,
            IC_NEXT to R.drawable.ic_tile_next, IC_PREV to R.drawable.ic_tile_prev,
            IC_VOL_DOWN to R.drawable.ic_tile_vol_down, IC_VOL_UP to R.drawable.ic_tile_vol_up,
        ).forEach { (id, res) ->
            b.addIdToImageMapping(
                id,
                ResourceBuilders.ImageResource.Builder()
                    .setAndroidResourceByResId(
                        ResourceBuilders.AndroidImageResourceByResId.Builder().setResourceId(res).build()
                    )
                    .build(),
            )
        }
        return Futures.immediateFuture(b.build())
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val RES_VERSION = "2"
        private const val ID_PREV = "prev"
        private const val ID_TOGGLE = "toggle"
        private const val ID_NEXT = "next"
        private const val ID_VOL_DOWN = "vol_down"
        private const val ID_VOL_UP = "vol_up"
        private const val IC_VOL_DOWN = "vol_down_ic"
        private const val IC_VOL_UP = "vol_up_ic"
        private const val IC_PLAY = "play"
        private const val IC_PAUSE = "pause"
        private const val IC_NEXT = "next_ic"
        private const val IC_PREV = "prev_ic"
        private const val ORANGE = 0xFFFF8A3D.toInt()
        private const val CARD = 0xFF2A2A30.toInt()
        private const val WHITE = 0xFFFFFFFF.toInt()
        private const val MUTED = 0xFF8E8E96.toInt()

        /** Ask the system to redraw the tile (called when the iPhone's now-playing changes). */
        fun refresh(context: Context) {
            getUpdater(context).requestUpdate(MusicTileService::class.java)
        }

        private fun layout(context: Context, device: DeviceParameters, s: BridgeStatus): LayoutElementBuilders.LayoutElement {
            val m = s.media
            val connected = s.running && m.available
            val title = when {
                !s.running -> "Bridge stopped"
                !m.available -> "iPhone not connected"
                m.title.isBlank() -> "Nothing playing"
                else -> m.title
            }
            val subtitle = when {
                !connected -> "Open WatchBridge"
                m.title.isBlank() -> "Play music on your iPhone"
                else -> listOf(m.artist, m.album).firstOrNull { it.isNotBlank() } ?: ""
            }

            val openApp = ModifiersBuilders.Clickable.Builder()
                .setId("open")
                .setOnClick(
                    ActionBuilders.LaunchAction.Builder()
                        .setAndroidActivity(
                            ActionBuilders.AndroidActivity.Builder()
                                .setPackageName(context.packageName)
                                .setClassName(MainActivity::class.java.name)
                                .addKeyToExtraMapping(
                                    MainActivity.EXTRA_PAGE,
                                    ActionBuilders.AndroidIntExtra.Builder().setValue(MainActivity.PAGE_MUSIC).build(),
                                )
                                .build()
                        )
                        .build()
                )
                .build()

            val info = LayoutElementBuilders.Column.Builder()
                .setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(openApp).build())
                .addContent(
                    Text.Builder(context, title).setTypography(Typography.TYPOGRAPHY_TITLE3)
                        .setColor(argb(WHITE)).setMaxLines(1).build()
                )
                .addContent(
                    Text.Builder(context, subtitle).setTypography(Typography.TYPOGRAPHY_CAPTION2)
                        .setColor(argb(MUTED)).setMaxLines(1).build()
                )
                .build()

            fun button(id: String, icon: String, size: Float, primary: Boolean) =
                Button.Builder(context, loadClick(id))
                    .setIconContent(icon)
                    .setSize(dp(size))
                    .setButtonColors(
                        if (primary) ButtonColors(ORANGE, 0xFF000000.toInt()) else ButtonColors(CARD, WHITE)
                    )
                    .build()

            val controls = LayoutElementBuilders.Row.Builder()
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .addContent(button(ID_PREV, IC_PREV, 40f, false))
                .addContent(spacer(8f))
                .addContent(button(ID_TOGGLE, if (m.playing) IC_PAUSE else IC_PLAY, 52f, true))
                .addContent(spacer(8f))
                .addContent(button(ID_NEXT, IC_NEXT, 40f, false))
                .build()

            val volume = LayoutElementBuilders.Row.Builder()
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .addContent(button(ID_VOL_DOWN, IC_VOL_DOWN, 30f, false))
                .addContent(spacer(8f))
                .addContent(
                    Text.Builder(context, if (m.volume >= 0) "${(m.volume * 100).toInt()}%" else "Vol")
                        .setTypography(Typography.TYPOGRAPHY_CAPTION2).setColor(argb(MUTED)).build()
                )
                .addContent(spacer(8f))
                .addContent(button(ID_VOL_UP, IC_VOL_UP, 30f, false))
                .build()

            val content = LayoutElementBuilders.Column.Builder()
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .addContent(info)
                .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(6f)).build())
                .addContent(if (connected) controls else LayoutElementBuilders.Spacer.Builder().setHeight(dp(1f)).build())
                .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(4f)).build())
                .addContent(if (connected) volume else LayoutElementBuilders.Spacer.Builder().setHeight(dp(1f)).build())
                .build()

            return PrimaryLayout.Builder(device)
                .setPrimaryLabelTextContent(
                    Text.Builder(context, m.app.ifBlank { "Now Playing" })
                        .setTypography(Typography.TYPOGRAPHY_CAPTION1).setColor(argb(ORANGE)).build()
                )
                .setContent(content)
                .build()
        }

        private fun loadClick(id: String) = ModifiersBuilders.Clickable.Builder()
            .setId(id)
            .setOnClick(ActionBuilders.LoadAction.Builder().build())
            .build()

        private fun spacer(w: Float) = LayoutElementBuilders.Spacer.Builder().setWidth(dp(w)).build()

        private fun argb(c: Int) = androidx.wear.protolayout.ColorBuilders.argb(c)
    }
}
