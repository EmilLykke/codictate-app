import "tsx/cjs";
import { ExpoConfig } from "expo/config";
import withKeyboardExtension from "./plugins/withKeyboardExtension";
import withCrispASR from "./plugins/withCrispASR";
import withLlama from "./plugins/withLlama";
import withFormattingAU from "./plugins/withFormattingAU";
import withParakeetCpp from "./plugins/withParakeetCpp";
import withOnnxRuntime from "./plugins/withOnnxRuntime";

const config: ExpoConfig = {
  name: "Codictate",
  slug: "codictate",
  version: "1.0.6",
  orientation: "portrait",
  icon: "./assets/icon.iconset/icon_512x512@2x.png",
  scheme: "codictateapp",
  userInterfaceStyle: "dark",
  ios: {
    icon: "./assets/icon.iconset/icon_512x512@2x.png",
    bundleIdentifier: "app.codictate",
    // Signs every target, extensions included. Prebuild recreates ios/ each run since
    // SDK 57, so a team picked in Xcode does not survive the next prebuild.
    appleTeamId: "L256GR2793",
    infoPlist: {
      ITSAppUsesNonExemptEncryption: false,
      NSMicrophoneUsageDescription:
        "Codictate uses the microphone to record your voice for on-device transcription.",
      UIBackgroundModes: ["audio"],
      LSApplicationQueriesSchemes: ["App-Prefs"],
    },
    entitlements: {
      "com.apple.security.application-groups": ["group.app.codictate"],
    },
  },
  android: {
    package: "app.codictate",
    permissions: ["android.permission.RECORD_AUDIO"],
    // The rest of the release manifest's permissions come from the module's
    // AndroidManifest.xml and the libraries it merges. These are what Expo's
    // template and expo-audio add without the app using them: no overlay
    // window, no shared storage (models live in app storage), and
    // MODIFY_AUDIO_SETTINGS only serves expo-audio's playback and recorder
    // APIs, which the app does not call (it uses only the permission request).
    blockedPermissions: [
      "android.permission.SYSTEM_ALERT_WINDOW",
      "android.permission.READ_EXTERNAL_STORAGE",
      "android.permission.WRITE_EXTERNAL_STORAGE",
      "android.permission.MODIFY_AUDIO_SETTINGS",
    ],
    adaptiveIcon: {
      backgroundColor: "#000000",
      foregroundImage: "./assets/images/icon.png",
    },
    predictiveBackGestureEnabled: false,
  },
  web: {
    output: "static",
    favicon: "./assets/images/icon.png",
  },
  extra: {
    eas: {
      projectId: "6d9b2adc-0482-4953-b3ec-8ea381f454e0",
      build: {
        experimental: {
          ios: {
            appExtensions: [
              {
                targetName: "CodictateDictationKeyboard",
                bundleIdentifier: "app.codictate.keyboard",
                entitlements: {
                  "com.apple.security.application-groups": [
                    "group.app.codictate",
                  ],
                  "inter-app-audio": true,
                },
              },
              {
                targetName: "CodictateFormattingAU",
                bundleIdentifier: "app.codictate.formattingau",
                entitlements: {
                  "com.apple.security.application-groups": [
                    "group.app.codictate",
                  ],
                },
              },
              {
                targetName: "ExpoWidgetsTarget",
                bundleIdentifier: "app.codictate.ExpoWidgetsTarget",
                entitlements: {
                  "com.apple.security.application-groups": [
                    "group.app.codictate",
                  ],
                },
              },
            ],
          },
        },
      },
    },
  },
  plugins: [
    "expo-router",
    "expo-asset",
    [
      "expo-build-properties",
      {
        ios: {
          deploymentTarget: "17.0",
        },
        android: {
          // ADR-0006: the engines are built for arm64-v8a only, so the app ships
          // only that ABI. Other ABIs would carry React Native's libraries but no
          // engine, and Play would offer the app to phones it cannot run on.
          buildArchs: ["arm64-v8a"],
        },
      },
    ],
    [
      "expo-widgets",
      {
        groupIdentifier: "group.app.codictate",
      },
    ],
    [
      "expo-splash-screen",
      {
        backgroundColor: "#000000",
        android: {
          image: "./assets/images/icon.png",
          imageWidth: 76,
        },
      },
    ],
    [
      "expo-audio",
      {
        microphonePermission:
          "Codictate uses the microphone to record your voice for on-device transcription.",
        // The app plays no audio. On Android this keeps expo-audio's
        // mediaPlayback foreground service and FOREGROUND_SERVICE_MEDIA_PLAYBACK
        // out of the manifest (Play asks for a declaration per foreground service
        // type). iOS keeps its audio background mode from ios.infoPlist above.
        enableBackgroundPlayback: false,
      },
    ],
    "expo-font",
    "expo-image",
    "expo-status-bar",
    "expo-web-browser",
  ],
  assetBundlePatterns: ["assets/models/*"],
  experiments: {
    typedRoutes: true,
    reactCompiler: true,
  },
};

// Expo runs config-plugin mods in reverse registration order, so the innermost
// wrapper here runs its mods last. withCrispASR must run after
// withKeyboardExtension, which rewrites the app target's HEADER_SEARCH_PATHS and
// FRAMEWORK_SEARCH_PATHS wholesale on every prebuild; withCrispASR appends the
// crispasr entries to whatever it leaves behind. withParakeetCpp and
// withOnnxRuntime (parakeet.cpp for Parakeet V3, Fluid Speech Pro and ekko;
// onnxruntime for ekko-pnc) sit inside it for the same reason.
// withFormattingAU (the Dictation AU) is innermost, so it runs last: it links the
// crispasr, llama, parakeet and onnxruntime references the other plugins add (were it
// first, they would find a reference and skip embedding their framework in the app),
// and it needs the keyboard target and the app's shared sources that
// withKeyboardExtension adds.
export default withKeyboardExtension(
  withCrispASR(
    withLlama(withParakeetCpp(withOnnxRuntime(withFormattingAU(config)))),
  ),
);
