import { SystemIcon } from '@/components/SystemIcon'
import type { SystemIconName } from '@/constants/system-icons'
import {
  InputAccessoryView,
  Keyboard,
  Pressable,
  StyleSheet,
  Text,
  TextInput,
  View,
} from 'react-native'
import type { TextInputSelectionChangeEvent } from 'react-native'
import { appColors, appFontFamily, appFontSize } from '@/constants/AppColors'

const INPUT_ACCESSORY_ID = 'dictation-composer'
/** InputAccessoryView is iOS-only; Android's Back key already hides the keyboard. */
const HAS_INPUT_ACCESSORY = process.env.EXPO_OS === 'ios'

type TextSelection = {
  start: number
  end: number
}

type CardDictationComposerProps = {
  value: string
  selection: TextSelection
  onChangeText: (text: string) => void
  onSelectionChange: (event: TextInputSelectionChangeEvent) => void
  onCopyPress: () => void
  onSharePress: () => void
  onClearPress: () => void
}

export function CardDictationComposer(props: CardDictationComposerProps) {
  const {
    value,
    selection,
    onChangeText,
    onSelectionChange,
    onCopyPress,
    onSharePress,
    onClearPress,
  } = props

  return (
    <>
      <View style={styles.card}>
        <TextInput
          multiline
          scrollEnabled
          value={value}
          selection={selection}
          onChangeText={onChangeText}
          onSelectionChange={onSelectionChange}
          placeholder="Dictate or type…"
          placeholderTextColor={appColors.foregroundSubtle}
          selectionColor="rgba(255,255,255,0.9)"
          style={styles.input}
          textAlignVertical="top"
          autoCorrect
          inputAccessoryViewID={
            HAS_INPUT_ACCESSORY ? INPUT_ACCESSORY_ID : undefined
          }
        />

        <View style={styles.actions}>
          <ActionButton
            icon="doc.on.doc"
            label="Copy"
            onPress={onCopyPress}
            tintColor="rgba(255,255,255,0.72)"
          />
          <ActionButton
            icon="square.and.arrow.up"
            label="Share"
            onPress={onSharePress}
            tintColor="rgba(255,255,255,0.72)"
          />
          <ActionButton
            icon="trash"
            label="Clear"
            onPress={onClearPress}
            tintColor="rgba(255,255,255,0.52)"
          />
        </View>
      </View>

      {HAS_INPUT_ACCESSORY ? (
        <InputAccessoryView nativeID={INPUT_ACCESSORY_ID}>
          <View style={styles.accessoryBar}>
            <Pressable
              onPress={Keyboard.dismiss}
              style={styles.doneButton}
              hitSlop={8}
            >
              <Text style={styles.doneLabel}>Done</Text>
            </Pressable>
          </View>
        </InputAccessoryView>
      ) : null}
    </>
  )
}

type ActionButtonProps = {
  icon: SystemIconName
  label: string
  onPress: () => void
  tintColor: string
}

function ActionButton(props: ActionButtonProps) {
  const { icon, label, onPress, tintColor } = props

  return (
    <Pressable
      onPress={onPress}
      style={({ pressed }) => [
        styles.actionButton,
        pressed && styles.actionButtonPressed,
      ]}
    >
      <SystemIcon name={icon} style={styles.actionIcon} tintColor={tintColor} />
      <Text style={styles.actionLabel} selectable>
        {label}
      </Text>
    </Pressable>
  )
}

export type { TextSelection }

const styles = StyleSheet.create({
  card: {
    flex: 1,
    width: '100%',
    maxWidth: 368,
    alignSelf: 'center',
    backgroundColor: appColors.paper,
    borderRadius: 22,
    borderCurve: 'continuous',
    paddingTop: 16,
    paddingHorizontal: 16,
    paddingBottom: 14,
    gap: 14,
    boxShadow: '0 8px 28px rgba(0, 0, 0, 0.32)',
  },
  input: {
    flex: 1,
    minHeight: 0,
    color: appColors.foreground,
    fontFamily: appFontFamily.sans,
    fontSize: appFontSize.body - 2,
    lineHeight: 29,
    padding: 0,
  },
  actions: {
    flexDirection: 'row',
    gap: 10,
  },
  actionButton: {
    flex: 1,
    minHeight: 44,
    borderRadius: 14,
    borderCurve: 'continuous',
    backgroundColor: 'rgba(255,255,255,0.08)',
    alignItems: 'center',
    justifyContent: 'center',
    flexDirection: 'row',
    gap: 7,
  },
  actionButtonPressed: {
    backgroundColor: 'rgba(255,255,255,0.14)',
  },
  actionIcon: {
    width: 16,
    height: 16,
  },
  actionLabel: {
    fontFamily: appFontFamily.sans,
    fontSize: 14,
    color: appColors.foregroundMuted,
  },
  accessoryBar: {
    backgroundColor: '#1c1c1e',
    borderTopWidth: StyleSheet.hairlineWidth,
    borderTopColor: 'rgba(255,255,255,0.1)',
    paddingHorizontal: 16,
    paddingVertical: 8,
    flexDirection: 'row',
    justifyContent: 'flex-end',
    alignItems: 'center',
  },
  doneButton: {
    paddingHorizontal: 4,
    paddingVertical: 4,
  },
  doneLabel: {
    fontFamily: appFontFamily.sans,
    fontSize: 17,
    fontWeight: '600',
    color: '#0A84FF',
  },
})
