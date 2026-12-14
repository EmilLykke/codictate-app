import * as Haptics from 'expo-haptics'
import { SystemIcon } from '@/components/SystemIcon'
import { useRouter } from 'expo-router'
import { Pressable, StyleSheet } from 'react-native'
import { appColors } from '@/constants/AppColors'

export function ButtonHeaderBack() {
  const router = useRouter()
  return (
    <Pressable
      onPress={() => {
        void Haptics.selectionAsync()
        router.back()
      }}
      style={styles.hit}
      accessibilityLabel="Back"
      accessibilityRole="button"
    >
      <SystemIcon
        name="chevron.left"
        style={styles.icon}
        tintColor={appColors.foreground}
      />
    </Pressable>
  )
}

const styles = StyleSheet.create({
  hit: {
    width: 44,
    height: 44,
    alignItems: 'center',
    justifyContent: 'center',
  },
  icon: {
    width: 22,
    height: 22,
  },
})
