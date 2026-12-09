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
     * Searches Edge Gallery / Download storage for a downloaded Gemma-4-E2B .litertlm bundle.
     * Returns "absolutePath|sizeBytes" if found, or null.
     */
    String findEdgeGalleryGemma4Model();

    /**
     * Streams a readable model file into writePipe on a background thread.
     * Returns null once streaming starts, or an error description on failure.
     */
    String copyFileToPipe(String sourcePath, in ParcelFileDescriptor writePipe);

    /**
     * Required by Shizuku UserService lifecycle to tear down the remote process.
     */
    void destroy();
}
