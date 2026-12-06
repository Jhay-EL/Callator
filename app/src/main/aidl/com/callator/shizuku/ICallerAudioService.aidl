package com.callator.shizuku;

import android.os.ParcelFileDescriptor;

interface ICallerAudioService {
    /**
     * Starts capturing call audio for the given MediaRecorder.AudioSource value
     * and writes raw 16kHz 16-bit mono PCM bytes to writePipe.
     * Returns null on success, or an error description on failure.
     */
    String startCapture(in ParcelFileDescriptor writePipe, int audioSource);

    /**
     * Stops any active capture and closes the pipe.
     */
    void stopCapture();

    /**
     * Required by Shizuku UserService lifecycle to tear down the remote process.
     */
    void destroy();
}
