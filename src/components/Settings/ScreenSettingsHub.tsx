import { SystemIcon } from '@/components/SystemIcon'
import { Link, type Href } from 'expo-router'
import { useEffect, useState } from 'react'
import { getFormattingModelStatus } from 'codictate-dictation'
import { Linking, Platform, Pressable, Text, View } from 'react-native'
import { labelForTranscriptionLanguageId } from '@/constants/transcription-languages'
import { appColors } from '@/constants/AppColors'
import { resolveTranscriptionLanguageId } from '@/constants/speech-models'
import { useTranscriptionLanguage } from '@/hooks/settings/transcription-language-context'
import { useSharedModelManagement } from '@/hooks/whisper/model-management-context'
import {
  SettingsHubActionButtonSection,
  SettingsHubKeyboardSection,
  SettingsHubWarmSessionSection,
} from '@/components/Settings/SettingsHubIosSections'
import {
  SettingsHubAndroidKeyboardSection,
  SettingsHubAndroidTileSection,
} from '@/components/Settings/SettingsHubAndroidSections'
import {
  SectionCard,
  SettingsScroll,
  settingsStyles as styles,
} from '@/components/Settings/settings-shared'
import { DictationReadinessBanner } from '@/components/DictationReadinessBanner'
import { useDictationReadiness } from '@/hooks/whisper/use-dictation-readiness'

const PRIVACY_POLICY_URL = 'https://codictate.app/privacy'

export function ScreenSettingsHub() {
  const isIos = Platform.OS === 'ios'
  const { languageId } = useTranscriptionLanguage()
  const { preferredVariant } = useSharedModelManagement()
  const readiness = useDictationReadiness()
  // Android hides S1-mini, the only Formatting Model, on phones with too little memory.
  // The Memory Tier never changes while the app runs, so one read is enough.
  const [formattingOffered, setFormattingOffered] = useState(true)
  useEffect(() => {
    void getFormattingModelStatus().then((status) =>
      setFormattingOffered(status.offered !== false)
    )
  }, [])
  // The row names the language that will actually run: a Locked Speech Model reads
  // Auto-detect as its own language.
  const effectiveLanguageId = resolveTranscriptionLanguageId(
    preferredVariant,
    languageId
  )

  return (
    <SettingsScroll>
      <DictationReadinessBanner readiness={readiness} />

      {isIos ? (
        <>
          <SettingsHubActionButtonSection />
          <SettingsHubKeyboardSection />
          <SettingsHubWarmSessionSection />
        </>
      ) : (
        <>
          <SettingsHubAndroidKeyboardSection />
          <SettingsHubAndroidTileSection />
        </>
      )}

      <SectionCard>
        <Link href="/settings/language" asChild>
          <Pressable style={styles.hubRow}>
            <View style={styles.hubRowMain}>
              <Text style={styles.hubRowTitle} selectable>
                Language
              </Text>
              <Text style={styles.hubRowSubtitle} selectable>
                {labelForTranscriptionLanguageId(effectiveLanguageId)}
              </Text>
            </View>
            <SystemIcon
              name="chevron.right"
              style={styles.chevron}
              tintColor={appColors.foregroundSubtle}
            />
          </Pressable>
        </Link>

        <Link href={'/settings/models' as Href} asChild>
          <Pressable style={styles.hubRow}>
            <View style={styles.hubRowMain}>
              <Text style={styles.hubRowTitle} selectable>
                Speech models
              </Text>
              <Text style={styles.hubRowSubtitle} selectable>
                Download and choose ASR model
              </Text>
            </View>
            <SystemIcon
              name="chevron.right"
              style={styles.chevron}
              tintColor={appColors.foregroundSubtle}
            />
          </Pressable>
        </Link>

        {formattingOffered ? (
          <Link href={'/settings/formatting' as Href} asChild>
            <Pressable style={styles.hubRow}>
              <View style={styles.hubRowMain}>
                <Text style={styles.hubRowTitle} selectable>
                  Formatting
                </Text>
                <Text style={styles.hubRowSubtitle} selectable>
                  Optional on-device English cleanup
                </Text>
              </View>
              <SystemIcon
                name="chevron.right"
                style={styles.chevron}
                tintColor={appColors.foregroundSubtle}
              />
            </Pressable>
          </Link>
        ) : null}

        <Link href={'/settings/licenses' as Href} asChild>
          <Pressable style={styles.hubRow}>
            <View style={styles.hubRowMain}>
              <Text style={styles.hubRowTitle} selectable>
                Open-source licenses
              </Text>
              <Text style={styles.hubRowSubtitle} selectable>
                Whisper, Hviske, Ekko, Parakeet, Fluid Speech Pro, Cohere
                Transcribe, S1-mini
              </Text>
            </View>
            <SystemIcon
              name="chevron.right"
              style={styles.chevron}
              tintColor={appColors.foregroundSubtle}
            />
          </Pressable>
        </Link>

        <Pressable
          style={styles.hubRow}
          accessibilityRole="link"
          onPress={() => Linking.openURL(PRIVACY_POLICY_URL)}
        >
          <View style={styles.hubRowMain}>
            <Text style={styles.hubRowTitle} selectable>
              Privacy Policy
            </Text>
            <Text style={styles.hubRowSubtitle} selectable>
              codictate.app/privacy
            </Text>
          </View>
          <SystemIcon
            name="arrow.up.right"
            style={styles.chevron}
            tintColor={appColors.foregroundSubtle}
          />
        </Pressable>
      </SectionCard>
    </SettingsScroll>
  )
}
