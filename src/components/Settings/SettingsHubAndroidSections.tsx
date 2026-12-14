import { useFocusEffect } from 'expo-router'
import * as Haptics from 'expo-haptics'
import { useCallback, useEffect, useState } from 'react'
import { AppState, Pressable, StyleSheet, Text } from 'react-native'
import {
  getKeyboardStatus,
  openKeyboardSettings,
  requestAddQuickSettingsTile,
  showKeyboardPicker,
  type KeyboardStatus,
  type QuickSettingsTileRequestResult,
} from 'codictate-dictation'
import { SystemIcon } from '@/components/SystemIcon'
import { appColors, appFontFamily } from '@/constants/AppColors'
import {
  SectionCard,
  settingsStyles as styles,
} from '@/components/Settings/settings-shared'

/** How often the status is re-read while the screen shows: the picker dialog sends no event. */
const STATUS_POLL_MS = 1500

function statusLine(status: KeyboardStatus): string {
  if (status.selected) return 'Codictate is your keyboard.'
  if (status.enabled) return 'Turned on. Choose it as your keyboard to use it.'
  return 'Turn on Codictate in your keyboard settings, then choose it.'
}

/**
 * The Codictate keyboard's setup on Android: whether it is turned on and chosen, the
 * system's keyboard list and its keyboard picker. iOS shows SettingsHubKeyboardSection.
 */
export function SettingsHubAndroidKeyboardSection() {
  const [status, setStatus] = useState<KeyboardStatus>(() =>
    getKeyboardStatus()
  )
  const refresh = useCallback(() => setStatus(getKeyboardStatus()), [])

  useFocusEffect(
    useCallback(() => {
      refresh()
      const timer = setInterval(refresh, STATUS_POLL_MS)
      return () => clearInterval(timer)
    }, [refresh])
  )

  // Back from the system's keyboard settings.
  useEffect(() => {
    const sub = AppState.addEventListener('change', (next) => {
      if (next === 'active') refresh()
    })
    return () => sub.remove()
  }, [refresh])

  const openSettings = async () => {
    await Haptics.selectionAsync()
    await openKeyboardSettings()
  }

  const choose = async () => {
    await Haptics.selectionAsync()
    await showKeyboardPicker()
  }

  return (
    <SectionCard>
      <Text style={styles.sectionLabel} selectable>
        Dictation keyboard
      </Text>
      <Text style={styles.hint} selectable>
        {statusLine(status)}
      </Text>
      {status.enabled ? null : (
        <Pressable
          onPress={() => void openSettings()}
          style={({ pressed }) => [
            styles.shortcutButton,
            pressed ? styles.rowPressed : null,
          ]}
          accessibilityRole="button"
          accessibilityLabel="Open keyboard settings"
        >
          <SystemIcon
            name="keyboard"
            style={styles.shortcutIcon}
            tintColor="#000000"
          />
          <Text style={styles.shortcutButtonText}>Open keyboard settings</Text>
        </Pressable>
      )}
      {status.enabled && !status.selected ? (
        <Pressable
          onPress={() => void choose()}
          style={({ pressed }) => [
            styles.shortcutButton,
            pressed ? styles.rowPressed : null,
          ]}
          accessibilityRole="button"
          accessibilityLabel="Choose keyboard"
        >
          <SystemIcon
            name="globe"
            style={styles.shortcutIcon}
            tintColor="#000000"
          />
          <Text style={styles.shortcutButtonText}>Choose keyboard</Text>
        </Pressable>
      ) : null}
      {status.enabled && status.selected ? (
        <Pressable
          onPress={() => void choose()}
          style={({ pressed }) => [
            local.secondaryButton,
            pressed ? styles.rowPressed : null,
          ]}
          accessibilityRole="button"
          accessibilityLabel="Switch keyboard"
        >
          <SystemIcon
            name="globe"
            style={styles.shortcutIcon}
            tintColor={appColors.foreground}
          />
          <Text style={local.secondaryButtonText}>Switch keyboard</Text>
        </Pressable>
      ) : null}
    </SectionCard>
  )
}

function tileResultLine(result: QuickSettingsTileRequestResult): string {
  if (result === 'added') return 'Added. Find Codictate in Quick Settings.'
  if (result === 'alreadyAdded')
    return 'Codictate is already in Quick Settings.'
  if (result === 'notAdded') return 'Not added. You can add it any time.'
  return 'Swipe down twice, tap the pencil and drag Codictate into your tiles.'
}

/**
 * The Quick Settings tile, Android's stand-in for the Action Button: the system's prompt to
 * add it. iOS shows SettingsHubActionButtonSection.
 */
export function SettingsHubAndroidTileSection() {
  const [result, setResult] = useState<QuickSettingsTileRequestResult | null>(
    null
  )

  const add = async () => {
    await Haptics.selectionAsync()
    setResult(await requestAddQuickSettingsTile())
  }

  return (
    <SectionCard>
      <Text style={styles.sectionLabel} selectable>
        Quick Settings tile
      </Text>
      <Text style={styles.hint} selectable>
        Start and stop dictation from Quick Settings, in any app. The text is
        copied to the clipboard.
      </Text>
      <Pressable
        onPress={() => void add()}
        style={({ pressed }) => [
          styles.shortcutButton,
          pressed ? styles.rowPressed : null,
        ]}
        accessibilityRole="button"
        accessibilityLabel="Add to Quick Settings"
      >
        <SystemIcon
          name="microphone.fill"
          style={styles.shortcutIcon}
          tintColor="#000000"
        />
        <Text style={styles.shortcutButtonText}>Add to Quick Settings</Text>
      </Pressable>
      {result ? (
        <Text style={styles.hint} selectable>
          {tileResultLine(result)}
        </Text>
      ) : null}
    </SectionCard>
  )
}

const local = StyleSheet.create({
  secondaryButton: {
    minHeight: 48,
    borderRadius: 16,
    borderCurve: 'continuous',
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 10,
    paddingHorizontal: 16,
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.24)',
  },
  secondaryButtonText: {
    fontFamily: appFontFamily.sans,
    fontSize: 15,
    fontWeight: '700',
    color: appColors.foreground,
  },
})
