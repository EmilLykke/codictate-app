import { SymbolView } from 'expo-symbols'
import { StyleSheet, type ViewStyle } from 'react-native'
import { SYSTEM_ICONS } from '@/constants/system-icons'
import type { SystemIconProps } from './SystemIcon'

/** The Material Symbol standing in for the SF Symbol iOS draws, sized from its style. */
export function SystemIcon({ name, style, tintColor }: SystemIconProps) {
  const flat = (StyleSheet.flatten(style) ?? {}) as ViewStyle
  const size = typeof flat.width === 'number' ? flat.width : 24
  return (
    <SymbolView
      name={{ android: SYSTEM_ICONS[name] }}
      size={size}
      tintColor={tintColor}
      style={flat}
    />
  )
}
