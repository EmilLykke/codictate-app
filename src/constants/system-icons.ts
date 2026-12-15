import type { AndroidSymbol } from 'expo-symbols'

/**
 * Every system icon the app draws: the SF Symbol iOS renders, and the Material
 * Symbol that stands in for it on Android.
 */
export const SYSTEM_ICONS = {
  'antenna.radiowaves.left.and.right': 'sensors',
  'arrow.up.right': 'open_in_new',
  checkmark: 'check',
  'checkmark.circle.fill': 'check_circle',
  'chevron.left': 'arrow_back',
  'chevron.right': 'chevron_right',
  'chevron.up.chevron.down': 'unfold_more',
  cpu: 'memory',
  'doc.on.doc': 'content_copy',
  'exclamationmark.triangle': 'warning',
  'exclamationmark.triangle.fill': 'warning',
  gearshape: 'settings',
  globe: 'language',
  keyboard: 'keyboard',
  lock: 'lock',
  'microphone.fill': 'mic',
  'square.and.arrow.down': 'download',
  'square.and.arrow.up': 'share',
  'stop.fill': 'stop',
  trash: 'delete',
  'wand.and.stars': 'auto_awesome',
  'xmark.circle': 'cancel',
  'xmark.circle.fill': 'cancel',
} as const satisfies Record<string, AndroidSymbol>

export type SystemIconName = keyof typeof SYSTEM_ICONS
