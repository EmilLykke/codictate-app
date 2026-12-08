import { Linking, Pressable, StyleSheet, Text, View } from 'react-native'
import { appColors, appFontFamily } from '@/constants/AppColors'
import {
  SectionCard,
  SettingsScroll,
  settingsStyles,
} from '@/components/Settings/settings-shared'

type LicenseEntry = {
  name: string
  copyright: string
  licenseType: string
  licenseUrl: string
  projectUrl: string
  /** Upstream NOTICE file, when the license requires one to be carried. */
  noticeUrl?: string
  /**
   * Verbatim upstream NOTICE text. Apache 2.0 section 4(d) lets a derivative
   * work carry these attributions in a display it generates, which is the path
   * this app takes: the built .ipa ships no NOTICE file, so this screen is
   * where the notice has to be readable.
   */
  noticeBody?: string
  note?: string
}

const s1MiniNoticeBody = `S1-mini-GGUF
Copyright 2026 Superwhisper

GGUF conversions of S1-mini, which is itself a derivative of Qwen3-0.6B,
Copyright 2024 Alibaba Cloud, licensed under the Apache License, Version 2.0.

Any use, distribution, or integration of this model, whether unmodified or
as part of a derivative work or product, must continue to identify it by its
original name, "S1-mini" by "Superwhisper", using that exact capitalization.
This restates the ADDITIONAL TERM of the LICENSE file, which is the
operative text.`

/** Verbatim NOTICE of the ekko-v1-tiny Mirror; it carries the required NVIDIA attribution. */
const ekkoV1TinyNoticeBody = `Ekko v1 Tiny is derived from nvidia/parakeet-rnnt-110m-da-dk.

Licensed by NVIDIA Corporation under the NVIDIA Open Model License.

Modifications by RyeAI include Danish domain adaptation and quantized runtime
artifacts. See the model card for training-data provenance, additional terms,
and the official NVIDIA license. The agreement is included at
\`LICENSES/NVIDIA-OPEN-MODEL-LICENSE.pdf\`.`

/** Verbatim NOTICE of the fluid-speech-pro Mirror; it carries FluidVoice's attribution. */
const fluidSpeechProNoticeBody = `Fluid Speech Pro
Copyright (c) 2026 FluidVoice. Licensed under CC BY 4.0 (see LICENSE).

This model is built on:
- NVIDIA Parakeet TDT 0.6B v3 (https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3), CC BY 4.0, NVIDIA Corporation.
- Moondream Parakeet Ultra (https://huggingface.co/moondream/parakeet-ultra), CC BY 4.0, Moondream.

Attribution for use: "Fluid Speech Pro by FluidVoice. Built on NVIDIA Parakeet TDT 0.6B v3 and Moondream Parakeet Ultra."`

/** Verbatim NOTICE of the ekko-pnc Mirror. */
const ekkoPncNoticeBody = `Ekko PnC v2 is derived from jonfd/electra-small-nordic (CC BY 4.0).

Modifications by RyeAI: a fused Danish punctuation and capitalization head,
a running-text fine-tune, a boundary-logit calibration folded into
the classifier bias, and ONNX exports. Training text included CoRal, FT Speech
and NST; CoRal and FT Speech punctuation was restored by GPT-4o (Azure OpenAI).

See MODEL_LICENSE.md and LICENSES/ for applicable terms and attribution.`

const licenses: LicenseEntry[] = [
  {
    name: 'OpenAI Whisper',
    copyright: 'Copyright (c) 2022 OpenAI',
    licenseType: 'MIT License',
    licenseUrl: 'https://github.com/openai/whisper/blob/main/LICENSE',
    projectUrl: 'https://github.com/openai/whisper',
    note:
      'Whisper is used for on-device speech recognition. ' +
      'Code and model weights are released under the MIT License.',
  },
  {
    name: 'whisper.cpp',
    copyright: 'Copyright (c) 2023-2026 The ggml authors',
    licenseType: 'MIT License',
    licenseUrl: 'https://github.com/ggerganov/whisper.cpp/blob/master/LICENSE',
    projectUrl: 'https://github.com/ggerganov/whisper.cpp',
    note:
      'C/C++ port of OpenAI Whisper. Its ggml inference code runs the Whisper ' +
      'speech models on device, linked through CrispASR.',
  },
  {
    name: 'CrispASR',
    copyright: 'Copyright (c) CrispStrobe',
    licenseType: 'MIT License',
    licenseUrl: 'https://github.com/CrispStrobe/CrispASR/blob/main/LICENSE',
    projectUrl: 'https://github.com/CrispStrobe/CrispASR',
    note:
      'ggml speech recognition runtime, linked as an xcframework. It loads the ' +
      'Whisper, the Hviske and the Cohere Transcribe speech models.',
  },
  {
    name: 'hviske-v5-tiny',
    copyright: 'Copyright syvai',
    licenseType: 'CC BY-NC 4.0',
    licenseUrl: 'https://creativecommons.org/licenses/by-nc/4.0/legalcode',
    projectUrl: 'https://huggingface.co/syvai/hviske-v5-tiny',
    note:
      'Danish speech recognition weights by syvai, used for on-device Danish ' +
      'dictation. Codictate downloads a GGUF conversion of the original weights ' +
      'that it mirrors at huggingface.co/emillykkegrann/hviske-v5-tiny-GGUF. ' +
      'Non-commercial use only.',
  },
  {
    name: 'ekko-v1-tiny',
    copyright:
      'Copyright RyeAI. Derived from nvidia/parakeet-rnnt-110m-da-dk, Copyright NVIDIA Corporation',
    licenseType: 'NVIDIA Open Model License + CC BY 4.0',
    licenseUrl:
      'https://huggingface.co/emillykkegrann/ekko-v1-tiny-GGUF/blob/d60b91ae714fdccf4ecd7a9f22a06b349c87ffc1/MODEL_LICENSE.md',
    projectUrl: 'https://huggingface.co/RyeAI/ekko-v1-tiny',
    noticeUrl:
      'https://huggingface.co/emillykkegrann/ekko-v1-tiny-GGUF/blob/d60b91ae714fdccf4ecd7a9f22a06b349c87ffc1/NOTICE',
    noticeBody: ekkoV1TinyNoticeBody,
    note:
      'Danish speech recognition weights by RyeAI, used for on-device Danish ' +
      'dictation. Codictate downloads the q5_0 GGUF unchanged from its mirror at ' +
      'huggingface.co/emillykkegrann/ekko-v1-tiny-GGUF. Licensed by NVIDIA ' +
      "Corporation under the NVIDIA Open Model License. RyeAI's modifications " +
      'are under CC BY 4.0, and the CoRal restrictions and the FT Speech terms ' +
      'also apply.',
  },
  {
    name: 'Cohere Transcribe 2 Nano',
    copyright: 'Copyright Cohere Labs',
    licenseType: 'Apache License 2.0',
    licenseUrl: 'https://www.apache.org/licenses/LICENSE-2.0',
    projectUrl: 'https://huggingface.co/CohereLabs/cohere-transcribe-2.0-nano',
    note:
      "Cohere Labs' speech recognition weights, used for on-device dictation " +
      "in 14 languages. Codictate downloads the CrispASR project's q4_k GGUF " +
      'conversion unchanged from ' +
      'huggingface.co/cstr/cohere-transcribe-2.0-nano-GGUF. The file is a ' +
      'converted and quantized copy, not the original weights.',
  },
  {
    name: 'parakeet.cpp',
    copyright: 'Copyright (c) 2026 the parakeet.cpp authors',
    licenseType: 'MIT License',
    licenseUrl: 'https://github.com/mudler/parakeet.cpp/blob/v0.6.1/LICENSE',
    projectUrl: 'https://github.com/mudler/parakeet.cpp',
    note:
      'On-device speech recognition runtime for Parakeet V3, Fluid Speech Pro ' +
      'and the Danish ekko speech model, linked as an xcframework with its own ' +
      'copy of ggml (Copyright (c) 2023-2026 The ggml authors, MIT License). ' +
      'Codictate builds it with a small change of its own that maps the model ' +
      'file into memory instead of copying it.',
  },
  {
    name: 'ekko-pnc',
    copyright:
      'Copyright RyeAI. Derived from jonfd/electra-small-nordic (CC BY 4.0)',
    licenseType: 'CC BY 4.0 + CoRal restrictions',
    licenseUrl:
      'https://huggingface.co/emillykkegrann/ekko-pnc-ONNX/blob/44b0483333423a31d36907f1d71dee7e71045a42/MODEL_LICENSE.md',
    projectUrl: 'https://huggingface.co/RyeAI/ekko-pnc',
    noticeUrl:
      'https://huggingface.co/emillykkegrann/ekko-pnc-ONNX/blob/44b0483333423a31d36907f1d71dee7e71045a42/NOTICE',
    noticeBody: ekkoPncNoticeBody,
    note:
      'Danish punctuation model by RyeAI (Ekko PnC v2), used to add ' +
      'punctuation and capitals to what the ekko speech model writes. ' +
      'Codictate downloads it unchanged from its mirror at ' +
      'huggingface.co/emillykkegrann/ekko-pnc-ONNX. Licensed under CC BY 4.0, ' +
      'subject to the CoRal restrictions in section 4 of its CORAL-LICENSE.',
  },
  {
    name: 'ONNX Runtime',
    copyright: 'Copyright (c) Microsoft Corporation',
    licenseType: 'MIT License',
    licenseUrl: 'https://github.com/microsoft/onnxruntime/blob/v1.30.0/LICENSE',
    projectUrl: 'https://github.com/microsoft/onnxruntime',
    noticeUrl:
      'https://github.com/microsoft/onnxruntime/blob/v1.30.0/ThirdPartyNotices.txt',
    note: 'On-device runtime for the ekko-pnc punctuation model.',
  },
  {
    name: 'NVIDIA Parakeet TDT v3',
    copyright: 'Copyright NVIDIA Corporation',
    licenseType: 'CC BY 4.0',
    licenseUrl: 'https://creativecommons.org/licenses/by/4.0/legalcode',
    projectUrl: 'https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3',
    note:
      'NVIDIA Parakeet TDT 0.6B v3 is the Parakeet V3 speech model, used for ' +
      'on-device speech recognition. Codictate downloads the parakeet.cpp ' +
      "project's q4_k GGUF conversion unchanged from its mirror at " +
      'huggingface.co/emillykkegrann/parakeet-tdt-0.6b-v3-GGUF. The file is a ' +
      'converted and quantized copy, not the original NeMo checkpoint.',
  },
  {
    name: 'Fluid Speech Pro by FluidVoice',
    copyright:
      'Copyright (c) 2026 FluidVoice. Built on NVIDIA Parakeet TDT 0.6B v3 and Moondream Parakeet Ultra',
    licenseType: 'CC BY 4.0',
    licenseUrl:
      'https://huggingface.co/emillykkegrann/fluid-speech-pro-GGUF/blob/c59a820aaa793c7ef5d65b2d80f64d941c6f6f51/LICENSE',
    projectUrl: 'https://huggingface.co/FluidVoice-Labs/fluid-speech-pro',
    noticeUrl:
      'https://huggingface.co/emillykkegrann/fluid-speech-pro-GGUF/blob/c59a820aaa793c7ef5d65b2d80f64d941c6f6f51/NOTICE',
    noticeBody: fluidSpeechProNoticeBody,
    note:
      'Fluid Speech Pro by FluidVoice. Built on NVIDIA Parakeet TDT 0.6B v3 and ' +
      "Moondream Parakeet Ultra. FluidVoice's fine-tune of Parakeet, used for " +
      'on-device speech recognition. Codictate downloads a q4_k quantization of ' +
      "FluidVoice's GGUF from its mirror at " +
      'huggingface.co/emillykkegrann/fluid-speech-pro-GGUF. It is a quantized ' +
      'copy, not the original.',
  },
  {
    name: 'S1-mini by Superwhisper',
    copyright: 'Copyright 2026 Superwhisper',
    licenseType: 'Apache License 2.0 + naming term',
    licenseUrl:
      'https://huggingface.co/superwhisper/s1-mini-GGUF/blob/main/LICENSE',
    projectUrl: 'https://huggingface.co/superwhisper/s1-mini-GGUF',
    noticeUrl:
      'https://huggingface.co/superwhisper/s1-mini-GGUF/blob/main/NOTICE',
    noticeBody: s1MiniNoticeBody,
    note:
      'English text-normalization model used for optional on-device transcript ' +
      'formatting. Distributed under Apache 2.0 with an additional requirement ' +
      'to retain the name “S1-mini” by “Superwhisper”.',
  },
  {
    name: 'llama.cpp',
    copyright: 'Copyright (c) 2023-2026 The ggml authors',
    licenseType: 'MIT License',
    licenseUrl: 'https://github.com/ggml-org/llama.cpp/blob/master/LICENSE',
    projectUrl: 'https://github.com/ggml-org/llama.cpp',
    note: 'On-device inference runtime used to run S1-mini.',
  },
  {
    name: 'Hex',
    copyright: 'Copyright (c) 2026 Christopher Langton',
    licenseType: 'MIT License',
    licenseUrl: 'https://github.com/anomalyco/hex/blob/dev/LICENSE',
    projectUrl: 'https://github.com/anomalyco/hex',
    note:
      "The keyboard's dictation without opening the app adapts Hex's " +
      'microphone capture.',
  },
  {
    name: 'ios-keyboard-dictation',
    copyright: 'Copyright (c) 2026 Stephan Cilliers',
    licenseType: 'MIT License',
    licenseUrl:
      'https://github.com/stephancill/ios-keyboard-dictation/blob/main/LICENSE',
    projectUrl: 'https://github.com/stephancill/ios-keyboard-dictation',
    note: 'The keyboard adapts its check that stops the microphone when the keyboard goes away.',
  },
]

const mitLicenseBody = `Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.`

export function ScreenSettingsLicenses() {
  return (
    <SettingsScroll>
      <Text style={settingsStyles.hint}>
        Codictate uses the following open-source software and models. Tap any
        license link to view the full text.
      </Text>

      {licenses.map((entry) => (
        <SectionCard key={entry.name}>
          <Text style={settingsStyles.hubRowTitle}>{entry.name}</Text>

          {entry.note ? <Text style={styles.note}>{entry.note}</Text> : null}

          <Text style={styles.copyright}>{entry.copyright}</Text>

          <View style={styles.linkRow}>
            <Pressable onPress={() => Linking.openURL(entry.licenseUrl)}>
              <Text style={styles.link}>{entry.licenseType}</Text>
            </Pressable>
            <Text style={styles.separator}>|</Text>
            <Pressable onPress={() => Linking.openURL(entry.projectUrl)}>
              <Text style={styles.link}>Project</Text>
            </Pressable>
            {entry.noticeUrl ? (
              <>
                <Text style={styles.separator}>|</Text>
                <Pressable onPress={() => Linking.openURL(entry.noticeUrl!)}>
                  <Text style={styles.link}>NOTICE</Text>
                </Pressable>
              </>
            ) : null}
          </View>

          {entry.licenseType === 'MIT License' ? (
            <Text style={styles.licenseBody}>{mitLicenseBody}</Text>
          ) : null}

          {entry.noticeBody ? (
            <Text style={styles.licenseBody}>{entry.noticeBody}</Text>
          ) : null}
        </SectionCard>
      ))}
    </SettingsScroll>
  )
}

const styles = StyleSheet.create({
  note: {
    fontFamily: appFontFamily.sans,
    fontSize: 13,
    lineHeight: 19,
    color: appColors.foregroundMuted,
  },
  copyright: {
    fontFamily: appFontFamily.sans,
    fontSize: 12,
    lineHeight: 18,
    color: appColors.foregroundSubtle,
  },
  linkRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
  },
  link: {
    fontFamily: appFontFamily.sans,
    fontSize: 14,
    color: '#60A5FA',
  },
  separator: {
    fontFamily: appFontFamily.sans,
    fontSize: 14,
    color: appColors.foregroundSubtle,
  },
  licenseBody: {
    fontFamily: appFontFamily.sans,
    fontSize: 10,
    lineHeight: 15,
    color: appColors.foregroundSubtle,
    marginTop: 4,
  },
})
