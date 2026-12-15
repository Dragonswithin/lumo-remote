/**
 * Lists permitted firmware menu actions and confirmations. Immutable lookup data has no I/O or
 * persistence.
 */
package app.lumoremote

internal val tvActions =
    mapOf(
        "timers/blank_screen" to R.string.confirm_timers_blank_screen,
        "network/test_connection/test_connection" to
            R.string.confirm_network_test_connection_test_connection,
        "network/test_connection/retest" to R.string.confirm_network_test_connection_retest,
        "$TV_ADMIN/service_reset" to R.string.confirm_system_reset_and_admin_service_reset,
    )

// Only PictureModes may execute these actions with the confirmed input and mode.
internal val pictureActions =
    mapOf(
        "picture/picture_mode_edit/delete_picture_mode" to
            R.string.confirm_picture_picture_mode_edit_delete_picture_mode,
        "picture/picture_mode_edit/reset_picture_mode" to
            R.string.confirm_picture_picture_mode_edit_reset_picture_mode,
    )
internal val barActions =
    mapOf(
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
        "system/reset_defaults" to (R.string.confirm_system_reset_defaults),
    )
internal val namedActions =
    mapOf(
        "picture/picture_mode_edit/save_picture_mode" to
            R.string.confirm_picture_picture_mode_edit_save_picture_mode
    )
