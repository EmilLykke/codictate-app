import { Image, type ImageStyle } from 'expo-image'
import type { StyleProp } from 'react-native'
import type { SystemIconName } from '@/constants/system-icons'

export type SystemIconProps = {
  name: SystemIconName
  style?: StyleProp<ImageStyle>
  tintColor?: string
}

/** An SF Symbol through expo-image. Android draws Material Symbols instead. */
export function SystemIcon({ name, style, tintColor }: SystemIconProps) {
  return (
    <Image
      source={`sf:${name}`}
      style={style}
      contentFit="contain"
      tintColor={tintColor}
    />
  )
}
