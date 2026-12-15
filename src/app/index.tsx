import { SystemIcon } from '@/components/SystemIcon'
import * as Clipboard from 'expo-clipboard'
import * as Haptics from 'expo-haptics'
import {
  Alert,
  KeyboardAvoidingView,
  Pressable,
  Share,
  StyleSheet,
  Text,
  View,
} from 'react-native'
import { Stack } from 'expo-router'
import { useEffect, useState } from 'react'
import { useSafeAreaInsets } from 'react-native-safe-area-context'
import Animated from 'react-native-reanimated'
import {
  CardDictationComposer,
  type TextSelection,
} from '@/components/Dictation/CardDictationComposer'
import { ButtonHeaderSettings } from '@/components/Settings/ButtonHeaderSettings'
import { RecordButton } from '@/components/Dictation/RecordButton'
import { appColors, appFontFamily, appFontSize } from '@/constants/AppColors'
import { speechModelSizeMb } from '@/constants/speech-models'
import { useRealtimeDictation } from '@/hooks/whisper/use-realtime-dictation'
import { useWarmSession } from '@/hooks/whisper/use-warm-session'
import { useSharedModelManagement } from '@/hooks/whisper/model-management-context'
import { WarmSessionBanner } from '@/components/Dictation/WarmSessionBanner'
import { DictationReadinessBanner } from '@/components/DictationReadinessBanner'
import { useDictationReadiness } from '@/hooks/whisper/use-dictation-readiness'
import { ModelLanguageChips } from '@/components/Dictation/ModelLanguageChips'
import { FormattingBar } from '@/components/Dictation/FormattingBar'
import { useFormattingSettings } from '@/hooks/settings/use-formatting-settings'
import { ModelSwitcherSheet } from '@/components/Dictation/ModelSwitcherSheet'
import { LanguageSwitcherSheet } from '@/components/Dictation/LanguageSwitcherSheet'
import { TRANSCRIPT_AREA_HEIGHT } from '@/constants/dictation-layout'
import {
  type NativeModelState,
  useNativeModel,
} from '@/hooks/whisper/use-native-model'

export default function Index() {
  const model = useNativeModel()

  return (
    <>
      <Stack.Screen
        options={{
          headerShown: true,
          title: 'Codictate',
          headerLargeTitle: false,
          headerTitleStyle: {
            fontFamily: appFontFamily.brand,
            fontSize: process.env.EXPO_OS === 'ios' ? 20 : 24,
          },
          headerRight: () => <ButtonHeaderSettings />,
        }}
      />
      {model.status === 'checking' || model.status === 'downloading' ? (
        <SetupScreen model={model} />
      ) : model.status === 'error' ? (
        <ErrorScreen error={model.error} onRetry={model.retry} />
      ) : (
        <DictationScreen />
      )}
    </>
  )
}

/**
 * The draft outlives DictationScreen, which can unmount while the JS runtime and the Host's
 * Dictation turn live on: on Android, Back finishes the Activity (and unmounts the whole
 * tree) when its task was not opened from the launcher, and on both platforms the screen
 * gives way to SetupScreen whenever the Speech Model is not ready. Kept in component state
 * only, the draft came back empty and a turn in flight landed in it alone.
 */
let keptDraft: { text: string; selection: TextSelection } = {
  text: '',
  selection: { start: 0, end: 0 },
}

function DictationScreen() {
  const insets = useSafeAreaInsets()
  const warmSession = useWarmSession()
  const modelMgmt = useSharedModelManagement()
  const readiness = useDictationReadiness()
  // Formatting lives on the home screen too, so the chip and the sheet share
  // one hook instance and stay in step.
  const formatting = useFormattingSettings()
  const { dictState, transcript, dictError, caution, start, stop, clear } =
    useRealtimeDictation()
  const [draft, setDraft] = useState(() => keptDraft.text)
  const [selection, setSelection] = useState<TextSelection>(
    () => keptDraft.selection
  )
  const [modelSheetVisible, setModelSheetVisible] = useState(false)
  const [languageSheetVisible, setLanguageSheetVisible] = useState(false)
  const isRecording = dictState === 'recording'
  const isProcessing = dictState === 'processing'

  const handleButtonPress = () => {
    if (isRecording) {
      stop()
    } else if (dictState === 'idle' && !readiness.blocked) {
      start()
    }
  }

  useEffect(() => {
    keptDraft = { text: draft, selection }
  }, [draft, selection])

  useEffect(() => {
    if (!transcript) return
    const next = insertTextIntoDraft(draft, transcript, selection)
    setDraft(next.text)
    setSelection(next.selection)
    clear()
  }, [clear, draft, selection, transcript])

  const handleCopyDraft = async () => {
    if (!draft.trim()) {
      Alert.alert('Nothing to copy', 'Dictate or type something first.')
      return
    }
    await Clipboard.setStringAsync(draft)
    await Haptics.notificationAsync(Haptics.NotificationFeedbackType.Success)
  }

  const handleShareDraft = async () => {
    if (!draft.trim()) {
      Alert.alert('Nothing to share', 'Dictate or type something first.')
      return
    }
    await Share.share({ message: draft })
  }

  const handleClearDraft = async () => {
    setDraft('')
    setSelection({ start: 0, end: 0 })
    await Haptics.selectionAsync()
  }

  return (
    <>
      <KeyboardAvoidingView
        style={[
          styles.dictationRoot,
          { paddingBottom: Math.max(insets.bottom, 12) },
        ]}
        // Android draws edge to edge, so the window does not resize for the keyboard.
        behavior={process.env.EXPO_OS === 'ios' ? 'padding' : 'height'}
      >
        <ModelLanguageChips
          modelVariant={modelMgmt.preferredVariant}
          onModelPress={() => setModelSheetVisible(true)}
          onLanguagePress={() => setLanguageSheetVisible(true)}
        />

        <View style={styles.transcriptSlot}>
          <CardDictationComposer
            value={draft}
            selection={selection}
            onChangeText={setDraft}
            onSelectionChange={(event) =>
              setSelection(event.nativeEvent.selection)
            }
            onCopyPress={() => void handleCopyDraft()}
            onSharePress={() => void handleShareDraft()}
            onClearPress={() => void handleClearDraft()}
          />
        </View>

        <FormattingBar settings={formatting} />

        <View style={styles.spacer} />

        {warmSession.isActive ? (
          <WarmSessionBanner onEnd={() => void warmSession.end()} />
        ) : null}

        <DictationReadinessBanner readiness={readiness} />

        {dictError ? (
          <View style={styles.errorBadge}>
            <Text style={styles.errorText} selectable>
              {dictError}
            </Text>
          </View>
        ) : null}

        <View style={styles.controlsColumn}>
          <RecordButton
            dictState={dictState}
            onPress={handleButtonPress}
            blocked={readiness.blocked}
          />
          <Text style={styles.hint}>
            {isRecording
              ? 'Tap to stop'
              : isProcessing
                ? 'Transcribing…'
                : readiness.blocked
                  ? 'Dictation unavailable'
                  : 'Tap to dictate'}
          </Text>
          {isProcessing && caution ? (
            <Text style={styles.hint}>{caution}</Text>
          ) : null}
        </View>
      </KeyboardAvoidingView>

      <ModelSwitcherSheet
        visible={modelSheetVisible}
        onClose={() => setModelSheetVisible(false)}
        management={modelMgmt}
      />
      <LanguageSwitcherSheet
        visible={languageSheetVisible}
        onClose={() => setLanguageSheetVisible(false)}
      />
    </>
  )
}

type SetupModelInput = Exclude<NativeModelState, { status: 'error' | 'ready' }>

function SetupScreen(props: { model: SetupModelInput }) {
  const { model } = props
  const isDownloading = model.status === 'downloading'
  const progress = isDownloading ? model.progress : 0
  const pct = Math.round(progress * 100)
  const variant = isDownloading ? model.variant : 'base'
  const approxMb = speechModelSizeMb(variant)

  return (
    <View style={styles.centeredFill}>
      <View style={styles.setupContent}>
        <Text style={styles.setupTitle}>
          {isDownloading ? 'Downloading speech model' : 'Loading…'}
        </Text>

        <View style={styles.progressTrack}>
          <Animated.View
            style={[
              styles.progressFill,
              {
                width: `${pct}%` as `${number}%`,
                transitionProperty: ['width'],
                transitionDuration: 300,
                transitionTimingFunction: 'ease-out',
              },
            ]}
          />
        </View>

        <Text style={styles.setupSubtitle}>
          {isDownloading ? `${pct}% · ~${approxMb} MB · one-time download` : ''}
        </Text>
      </View>
    </View>
  )
}

function ErrorScreen({
  error,
  onRetry,
}: {
  error: string
  onRetry: () => void
}) {
  return (
    <View style={styles.centeredFill}>
      <SystemIcon
        name="exclamationmark.triangle"
        style={styles.errorIcon}
        tintColor="rgba(255,255,255,0.4)"
      />
      <Text style={styles.errorTitle} selectable>
        Failed to load model
      </Text>
      <Text style={styles.errorBody} selectable>
        {error}
      </Text>
      <Pressable onPress={onRetry} style={styles.retryButton}>
        <Text style={styles.retryLabel}>Try again</Text>
      </Pressable>
    </View>
  )
}

const styles = StyleSheet.create({
  dictationRoot: {
    flex: 1,
    backgroundColor: appColors.page,
    paddingHorizontal: 24,
    paddingTop: 12,
  },
  transcriptSlot: {
    // Fixed height on roomy phones; shrinks rather than overflowing on short ones.
    height: TRANSCRIPT_AREA_HEIGHT,
    flexShrink: 1,
    minHeight: 180,
    width: '100%',
    maxWidth: 368,
    alignSelf: 'center',
  },
  spacer: {
    flex: 1,
    minHeight: 0,
  },
  centeredFill: {
    flex: 1,
    backgroundColor: appColors.page,
    alignItems: 'center',
    justifyContent: 'center',
    paddingHorizontal: 32,
    gap: 16,
  },
  controlsColumn: {
    alignItems: 'center',
    gap: 6,
    paddingBottom: 32,
  },
  hint: {
    fontFamily: appFontFamily.sans,
    fontSize: 14,
    color: appColors.foregroundSubtle,
    letterSpacing: 0.2,
    textAlign: 'center',
    paddingHorizontal: 16,
  },
  errorBadge: {
    paddingVertical: 10,
    paddingHorizontal: 16,
    borderRadius: 12,
    backgroundColor: 'rgba(220,38,38,0.15)',
    maxWidth: 368,
    alignSelf: 'center',
  },
  errorText: {
    fontFamily: appFontFamily.sans,
    fontSize: 14,
    color: '#FCA5A5',
    textAlign: 'center',
    lineHeight: 22,
  },
  // Setup screen
  setupContent: {
    alignItems: 'center',
    gap: 12,
    width: '100%',
    maxWidth: 300,
  },
  setupTitle: {
    fontFamily: appFontFamily.sans,
    fontSize: appFontSize.body - 2,
    color: appColors.foreground,
    letterSpacing: 0.2,
  },
  progressTrack: {
    width: '100%',
    height: 3,
    borderRadius: 2,
    backgroundColor: 'rgba(255,255,255,0.1)',
    overflow: 'hidden',
  },
  progressFill: {
    height: '100%',
    borderRadius: 2,
    backgroundColor: 'rgba(255,255,255,0.7)',
  },
  setupSubtitle: {
    fontFamily: appFontFamily.sans,
    fontSize: 13,
    color: appColors.foregroundSubtle,
    letterSpacing: 0.1,
  },
  // Error screen
  errorIcon: {
    width: 40,
    height: 40,
    marginBottom: 4,
  },
  errorTitle: {
    fontFamily: appFontFamily.sans,
    fontSize: appFontSize.body - 2,
    color: appColors.foreground,
  },
  errorBody: {
    fontFamily: appFontFamily.sans,
    fontSize: 14,
    color: appColors.foregroundMuted,
    textAlign: 'center',
    lineHeight: 22,
  },
  retryButton: {
    marginTop: 8,
    paddingVertical: 12,
    paddingHorizontal: 28,
    borderRadius: 50,
    backgroundColor: 'rgba(255,255,255,0.1)',
    borderCurve: 'continuous',
  },
  retryLabel: {
    fontFamily: appFontFamily.sans,
    fontSize: 16,
    color: appColors.foreground,
  },
})

function insertTextIntoDraft(
  draft: string,
  insertedText: string,
  selection: TextSelection
): { text: string; selection: TextSelection } {
  const before = draft.slice(0, selection.start)
  const after = draft.slice(selection.end)
  const leadingSpacer =
    before.length > 0 && !/[\s([{'"-]$/.test(before) ? ' ' : ''
  const trailingSpacer =
    after.length > 0 && !/^[\s,.;:!?)}\]'"-]/.test(after) ? ' ' : ''
  const merged = `${before}${leadingSpacer}${insertedText}${trailingSpacer}${after}`
  const cursor = before.length + leadingSpacer.length + insertedText.length

  return {
    text: merged,
    selection: { start: cursor, end: cursor },
  }
}
