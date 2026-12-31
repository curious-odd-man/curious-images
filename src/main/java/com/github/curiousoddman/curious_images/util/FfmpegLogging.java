package com.github.curiousoddman.curious_images.util;

import lombok.experimental.UtilityClass;
import org.bytedeco.ffmpeg.global.avutil;

/**
 * FFmpeg writes warnings and a description of every opened file straight to the console. Call
 * {@link #errorsOnly()} before using a frame grabber.
 */
@UtilityClass
public class FfmpegLogging {
    public static void errorsOnly() {
        avutil.av_log_set_level(avutil.AV_LOG_ERROR);
    }
}
