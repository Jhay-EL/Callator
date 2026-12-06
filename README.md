# Callator

Callator is an Android dialer and live call-translation app built with Kotlin and Jetpack Compose. It captures remote caller audio via Shizuku, performs on-device Italian-to-English speech recognition and translation, and generates on-device reply suggestions grounded in your personal AI Context notes.

## Features

- **Default Dialer & In-Call UI**: Full `InCallService` dialer integration (`Keypad`, `Recents`, `Contacts`, `AI Notes`, and `Settings` tabs, plus a dedicated `InCallActivity` and lock-screen/notification controls).
- **Caller Audio Capture via Shizuku**: Streams 16 kHz PCM audio over an AIDL `ParcelFileDescriptor` pipe using `ShizukuAudioUserService` (`VOICE_DOWNLINK` caller-only capture with `VOICE_CALL` fallback).
- **On-Device Live Translation (IT → EN)**:
  - **On-Device Fast**: Streaming Italian speech recognition via ML Kit GenAI Speech Recognition paired with offline ML Kit Translate (`IT → EN`).
  - **On-Device Context (Nano)**: Context-aware translation using Gemini Nano via AICore and your AI Context notes.
- **On-Device Reply Suggestions**: Generates bilingual (`IT + EN`), Italian-only, or English-only reply suggestions via Gemini Nano (`mlkit-genai-prompt`) with `Auto`, `Formal`, and `Informal` tone modes.
- **Call Recording & History**: Records call audio to WAV (`CallRecorder`), persists call records (`CallHistoryStore`), and supports local playback/TTS audio (`LocalTtsAudioPlayer`).

## Tech Stack

- **Language & Build**: Kotlin `2.2.21`, Android Gradle Plugin `9.5.3`, Java `17`
- **SDK**: `minSdk = 26`, `targetSdk = 36`, `compileSdk = 37`
- **UI**: Jetpack Compose (`composeBom 2026.09.00`), Material 3 (`1.5.0`)
- **On-Device AI & Speech**:
  - `com.google.mlkit:genai-prompt`
  - `com.google.mlkit:genai-speech-recognition`
  - `com.google.mlkit:translate`
- **Privileged Audio Bridge**: `dev.rikka.shizuku:api` & `dev.rikka.shizuku:provider` (`13.1.5`)

## Project Structure

```text
app/src/
├── main/
│   ├── aidl/com/callator/shizuku/   # ICallerAudioService.aidl
│   ├── java/com/callator/
│   │   ├── audio/                   # WAV call recorder & PCM utilities
│   │   ├── data/                    # Settings, contacts, AI context & call history stores
│   │   ├── network/                 # On-device translation, Gemini Nano replies & TTS
│   │   ├── service/                 # CallTranslationController & foreground service
│   │   ├── shizuku/                 # Shizuku audio bridge & remote UserService
│   │   ├── telecom/                 # InCallService, dialer role helper, ringtone & notifications
│   │   └── ui/                      # MainActivity, InCallActivity, screens & components
│   └── res/
└── test/java/com/callator/          # Unit tests
```

## Getting Started

1. **Prerequisites**:
   - Android Studio / JDK 17
   - Android SDK matching `compileSdk = 37`
   - On-device testing: an Android device (`API 26+`) with [Shizuku](https://shizuku.rikka.app/) installed and running for call audio capture, plus AICore / ML Kit model support for on-device Gemini Nano and speech recognition features.
2. **Configure local SDK path**:
   Create `local.properties` in the project root (ignored by Git) pointing to your Android SDK:
   ```properties
   sdk.dir=/path/to/Android/sdk
   ```
3. **Build & Run Unit Tests**:
   ```bash
   ./gradlew testDebugUnitTest
   ./gradlew assembleDebug
   ```
