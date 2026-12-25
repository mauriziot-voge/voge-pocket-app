// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto.aa

import dev.zanderp.opencfmoto.aa.proto.Media

/**
 * Video channel: the part of its picture Android Auto must leave empty has changed, without starting the session again.
 * Pixels of the coded picture. Used to give the dashcam its own column beside the map.
 */
class UiMarginsUpdate(left: Int, top: Int, right: Int, bottom: Int) : AapMessage(
    Channel.ID_VID, Media.MsgType.MEDIA_MESSAGE_UPDATE_UI_CONFIG_REQUEST_VALUE,
    Media.UpdateUiConfigRequest.newBuilder().setUiConfig(
        Media.UiConfig.newBuilder().setMargins(Media.Insets.newBuilder().setLeft(left).setTop(top).setRight(right).setBottom(bottom))
    ).build(),
)
