/**
 * Lists permitted firmware menu actions and confirmations. Immutable lookup data has no I/O or
 * persistence.
 */
package app.lumoremote

internal const val TV_ADS = "$TV_ADMIN/advertising"
internal const val RESET_AD_ID = "tvad_id_reset"
internal const val CALIBRATION = "picture/color_calibration"
internal const val RESET_TUNER = "reset_color_tuner"
internal const val TV_RESTART = "$TV_ADMIN/service_reset"

private val connectionTests = mapOf(
    "network/test_connection/test_connection" to R.string.confirm_network_test,
    "network/test_connection/retest" to R.string.confirm_network_test,
)

internal val tvActions =
    connectionTests + mapOf(
        "timers/blank_screen" to R.string.confirm_timers_blank_screen,
        TV_RESTART to R.string.confirm_system_reset_and_admin_service_reset,
        "$TV_ADS/$RESET_AD_ID" to R.string.confirm_ad_reset,
    )

// Only PictureModes may execute these actions with the confirmed input and mode.
internal val pictureActions =
    mapOf(
        "$CALIBRATION/$RESET_TUNER" to R.string.confirm_tuner_reset,
        "picture/picture_mode_edit/delete_picture_mode" to
            R.string.confirm_picture_picture_mode_edit_delete_picture_mode,
        "picture/picture_mode_edit/reset_picture_mode" to
            R.string.confirm_picture_picture_mode_edit_reset_picture_mode,
    )
internal val barActions =
    connectionTests + mapOf(
        "system/speaker_test/automatic" to R.string.confirm_system_speaker_test_automatic,
        "system/speaker_test/left" to R.string.confirm_system_speaker_test_left,
        "system/speaker_test/right" to R.string.confirm_system_speaker_test_right,
        "system/speaker_test/subwoofer" to R.string.confirm_system_speaker_test_subwoofer,
        "audio/bluetooth_pair" to R.string.confirm_audio_bluetooth_pair,
        "system/subwoofer_pair" to R.string.confirm_system_subwoofer_pair,
        "system/input_auto_detect" to R.string.confirm_system_input_auto_detect,
        "system/program_remote/learn_volume_up" to
            (R.string.confirm_system_program_remote_learn_volume_up),
        "system/program_remote/learn_volume_down" to
            (R.string.confirm_system_program_remote_learn_volume_down),
        "system/program_remote/learn_volume_mute" to
            R.string.confirm_system_program_remote_learn_volume_mute,
    )
internal val resetActions =
    mapOf(
        "$TV_ADMIN/$TV_FACTORY_RESET" to (R.string.confirm_system_reset_and_admin_factory_reset),
        BAR_RESET to (R.string.confirm_system_reset_defaults),
    )
internal val namedActions =
    mapOf(
        "$EDIT_MODES/$SAVE_MODE" to
            R.string.confirm_picture_picture_mode_edit_save_picture_mode
    )
