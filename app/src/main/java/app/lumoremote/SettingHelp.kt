/**
 * Looks up contextual firmware setting explanations for Compose. Pure in-memory presentation data
 * has no I/O, persistence or failure side effects. Unknown settings omit the help button.
 */
package app.lumoremote

private val explanations =
    mapOf(
        "tv_speakers" to R.string.help_tv_speakers,
        "surround_sound" to R.string.help_surround_sound,
        "volume_leveling" to R.string.help_volume_leveling,
        "volume_control_display" to R.string.help_volume_control_display,
        "digital_audio_out" to R.string.help_digital_audio_out,
        "analog_audio_out" to R.string.help_analog_audio_out,
        "balance" to R.string.help_balance,
        "lip_sync" to R.string.help_lip_sync,
        "audio_mode" to R.string.help_audio_mode,
        "picture/color_calibration/picture_mode" to R.string.help_calibration_picture_mode,
        "picture_mode" to R.string.help_picture_mode,
        "auto_brightness_control" to R.string.help_auto_brightness_control,
        "backlight" to R.string.help_backlight,
        "brightness" to R.string.help_brightness,
        "contrast" to R.string.help_contrast,
        "color" to R.string.help_color,
        "tint" to R.string.help_tint,
        "sharpness" to R.string.help_sharpness,
        "color_temperature" to R.string.help_color_temperature,
        "color_space" to R.string.help_color_space,
        "gamma" to R.string.help_gamma,
        "black_detail" to R.string.help_black_detail,
        "active_led_zones" to R.string.help_active_led_zones,
        "reduce_signal_noise" to R.string.help_reduce_signal_noise,
        "reduce_block_noise" to R.string.help_reduce_block_noise,
        "game_low_latency" to R.string.help_game_low_latency,
        "film_mode" to R.string.help_film_mode,
        "clear_action" to R.string.help_clear_action,
        "reduce_judder" to R.string.help_reduce_judder,
        "reduce_motion_blur" to R.string.help_reduce_motion_blur,
        "lock_unlock_picture_mode" to R.string.help_lock_unlock_picture_mode,
        "11_point_balance" to R.string.help_11_point_balance,
        "color_tuner_table" to R.string.help_color_tuner_table,
        "smpte_test_pattern" to R.string.help_smpte_test_pattern,
        "flat_test_pattern" to R.string.help_flat_test_pattern,
        "ramp_test_pattern" to R.string.help_ramp_test_pattern,
        "uniformity_analyzer_test_pattern" to R.string.help_uniformity_analyzer_test_pattern,
        "lut_selection_computer" to R.string.help_lut_selection_computer,
        "lut_selection_cool" to R.string.help_lut_selection_cool,
        "lut_selection_normal" to R.string.help_lut_selection_normal,
        "aspect_ratio" to R.string.help_aspect_ratio,
        "power_mode" to R.string.help_power_mode,
        "power_indicator" to R.string.help_power_indicator,
        "cec_function" to R.string.help_cec_function,
        "device_discovery" to R.string.help_device_discovery,
        "automatic_time" to R.string.help_automatic_time,
        "store_demo" to R.string.help_store_demo,
        "smart_interactivity" to R.string.help_smart_interactivity,
        "limit_ad_tracking" to R.string.help_limit_ad_tracking,
        "ad_replacement" to R.string.help_ad_replacement,
        "service_reset" to R.string.help_service_reset,
        TV_FACTORY_RESET to R.string.help_factory_reset,
        "service_check" to R.string.help_service_check,
        "cast_name" to R.string.help_cast_name,
        "hide_input" to R.string.help_hide_input,
        "closed_captions_enabled" to R.string.help_closed_captions_enabled,
        "auto_power_off_timer" to R.string.help_auto_power_off_timer,
        "soundbar:sleep_timer" to R.string.help_bar_sleep_timer,
        "sleep_timer" to R.string.help_sleep_timer,
        "dhcp_mode" to R.string.help_dhcp_mode,
        "test_connection" to R.string.help_test_connection,
        "soundbar:test_connection" to R.string.help_test_connection,
        "hidden_network_info" to R.string.help_hidden_network_info,
        "manual_setup_info" to R.string.help_manual_setup_info,
        "soundbar:trusurround" to R.string.help_bar_trusurround,
        "soundbar:truvolume" to R.string.help_bar_truvolume,
        "soundbar:eq" to R.string.help_bar_eq,
        "soundbar:subwoofer" to R.string.help_bar_subwoofer,
        "soundbar:system/speaker_test/automatic" to R.string.help_bar_system_speaker_test_automatic,
        "soundbar:system/speaker_test/left" to R.string.help_bar_system_speaker_test_left,
        "soundbar:system/speaker_test/right" to R.string.help_bar_system_speaker_test_right,
        "soundbar:system/speaker_test/subwoofer" to R.string.help_bar_system_speaker_test_subwoofer,
        "soundbar:dhcp_mode" to R.string.help_bar_dhcp_mode,
        "soundbar:network/manual_setup_info/dhcp" to R.string.help_bar_dhcp_mode,
        "soundbar:cast_name" to R.string.help_bar_cast_name,
        "soundbar:tos_accepted" to R.string.help_bar_tos_accepted,
        "soundbar:reset_defaults" to R.string.help_bar_reset_defaults,
        "soundbar:bluetooth_pair" to R.string.help_bar_bluetooth_pair,
        "soundbar:input_auto_detect" to R.string.help_bar_input_auto_detect,
        "soundbar:vizio_tv_remote" to R.string.help_bar_vizio_tv_remote,
        "soundbar:learn_volume_up" to R.string.help_bar_learn_volume_up,
        "soundbar:learn_volume_down" to R.string.help_bar_learn_volume_down,
        "soundbar:learn_volume_mute" to R.string.help_bar_learn_volume_mute,
        "soundbar:eco_power" to R.string.help_bar_eco_power,
        "soundbar:subwoofer_pair" to R.string.help_bar_subwoofer_pair,
        "soundbar:google_privacy_policy" to R.string.help_bar_google_privacy_policy,
    )

internal fun settingHelp(device: String, folder: String, name: String): Int? {
    val prefix = if (device == "soundbar") "soundbar:" else ""
    return explanations["$prefix$folder/$name"] ?: explanations["$prefix$name"]
}

/** Explain only a device restriction. A busy screen or an unrelated draft can also disable a widget. */
internal fun MenuEntry.availabilityHint(): Int? = when {
    enabled || fixed || kind == ControlKind.INFO -> null
    canOpen -> R.string.inactive_menu_note
    kind == ControlKind.CHOICE && choices.isEmpty() -> R.string.no_setting_choices
    kind == ControlKind.RANGE && range()?.lastIndex == 0L -> R.string.issue_range_read_only
    name == "backlight" -> R.string.locked_backlight
    name == "auto_brightness_control" -> R.string.locked_auto_brightness
    name in setOf("reduce_judder", "reduce_motion_blur", "reduce_signal_noise", "reduce_block_noise") ->
        R.string.locked_processing
    name == "color_space" || name == "film_mode" -> R.string.locked_video_signal
    name == "timezone" || name == "daylight_savings_time" || name == "date_time" -> R.string.locked_time
    name.startsWith("lut_selection_") -> R.string.locked_lut
    name == "reset_picture_mode" -> R.string.locked_reset_mode
    name == "delete_picture_mode" -> R.string.locked_delete_mode
    name == RESET_TUNER -> R.string.locked_tuner_reset
    else -> R.string.setting_locked_now
}
