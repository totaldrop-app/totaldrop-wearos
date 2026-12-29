// SPDX-FileCopyrightText: 2026 The TotalDrop Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package app.totaldrop.wear.tile

import android.content.Context
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material3.ButtonDefaults.filledButtonColors
import androidx.wear.protolayout.material3.ButtonDefaults.filledTonalButtonColors
import androidx.wear.protolayout.material3.Typography
import androidx.wear.protolayout.material3.materialScope
import androidx.wear.protolayout.material3.primaryLayout
import androidx.wear.protolayout.material3.text
import androidx.wear.protolayout.material3.textButton
import androidx.wear.protolayout.types.layoutString
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import app.totaldrop.wear.JniTotalDropWearBridge
import app.totaldrop.wear.MainActivity
import app.totaldrop.wear.R
import com.google.common.util.concurrent.ListenableFuture
import java.util.Locale

/**
 * Wear OS Material 3 Quick Transfer Tile (ADR 0029):
 * provides one-tap Receive and Quick Send entry points directly from the watch Tile carousel,
 * localizing labels via compiled-in Rust `totaldrop-l10n` across all 35 languages.
 */
class TotalDropTileService : TileService() {
    override fun onTileRequest(
        requestParams: RequestBuilders.TileRequest,
    ): ListenableFuture<TileBuilders.Tile> {
        val bridge = JniTotalDropWearBridge()
        val tag = Locale.getDefault().toLanguageTag()
        val l10n = bridge.l10nBundle(tag, Locale.getDefault(Locale.Category.FORMAT).toLanguageTag())
        val layout = buildTileLayout(
            context = this,
            deviceConfiguration = requestParams.deviceConfiguration,
            receiveLabel = l10n["homeReceiveTitle"],
            sendLabel = l10n["sendText"],
        )
        val tile = TileBuilders.Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            .setTileTimeline(
                TimelineBuilders.Timeline.fromLayoutElement(layout),
            )
            .build()
        return CallbackToFutureAdapter.getFuture { completer ->
            completer.set(tile)
            "totaldrop-tile-response"
        }
    }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest,
    ): ListenableFuture<ResourceBuilders.Resources> {
        val resources = ResourceBuilders.Resources.Builder()
            .setVersion(RESOURCES_VERSION)
            .addIdToImageMapping(
                ID_BEAM_DROP_ICON,
                ResourceBuilders.ImageResource.Builder()
                    .setAndroidResourceByResId(
                        ResourceBuilders.AndroidImageResourceByResId.Builder()
                            .setResourceId(R.drawable.ic_beam_drop_monochrome)
                            .build(),
                    )
                    .build(),
            )
            .build()
        return CallbackToFutureAdapter.getFuture { completer ->
            completer.set(resources)
            "totaldrop-tile-resources"
        }
    }

    companion object {
        const val EXTRA_TILE_ROUTE = "app.totaldrop.wear.TILE_ROUTE"
        const val ROUTE_RECEIVE = "receive"
        const val ROUTE_SEND = "send"
        private const val RESOURCES_VERSION = "1"
        private const val ID_BEAM_DROP_ICON = "beam_drop_icon"

        internal fun buildTileLayout(
            context: Context,
            deviceConfiguration: DeviceParametersBuilders.DeviceParameters,
            receiveLabel: String,
            sendLabel: String,
        ): LayoutElementBuilders.LayoutElement =
            materialScope(
                context = context,
                deviceConfiguration = deviceConfiguration,
                allowDynamicTheme = true,
            ) {
                primaryLayout(
                    titleSlot = {
                        text(
                            text = "TotalDrop".layoutString,
                            typography = Typography.TITLE_SMALL,
                        )
                    },
                    mainSlot = {
                        LayoutElementBuilders.Column.Builder()
                            .setWidth(expand())
                            .addContent(
                                textButton(
                                    onClick = ModifiersBuilders.Clickable.Builder()
                                        .setId("tile_receive")
                                        .setOnClick(launchMainAction(context, ROUTE_RECEIVE))
                                        .build(),
                                    width = expand(),
                                    colors = filledButtonColors(),
                                    labelContent = {
                                        text(text = receiveLabel.layoutString)
                                    },
                                ),
                            )
                            .addContent(
                                LayoutElementBuilders.Spacer.Builder()
                                    .setHeight(androidx.wear.protolayout.DimensionBuilders.dp(6f))
                                    .build(),
                            )
                            .addContent(
                                textButton(
                                    onClick = ModifiersBuilders.Clickable.Builder()
                                        .setId("tile_send")
                                        .setOnClick(launchMainAction(context, ROUTE_SEND))
                                        .build(),
                                    width = expand(),
                                    colors = filledTonalButtonColors(),
                                    labelContent = {
                                        text(text = sendLabel.layoutString)
                                    },
                                ),
                            )
                            .build()
                    },
                )
            }

        private fun launchMainAction(context: Context, route: String): ActionBuilders.LaunchAction =
            ActionBuilders.LaunchAction.Builder()
                .setAndroidActivity(
                    ActionBuilders.AndroidActivity.Builder()
                        .setPackageName(context.packageName)
                        .setClassName(MainActivity::class.java.name)
                        .addKeyToExtraMapping(
                            EXTRA_TILE_ROUTE,
                            ActionBuilders.stringExtra(route),
                        )
                        .build(),
                )
                .build()
    }
}
