import { SystemIcon } from '@/components/SystemIcon'
import { Pressable, StyleSheet, Text, View } from 'react-native'
import { appColors, appFontFamily } from '@/constants/AppColors'
import {
  SectionCard,
  SettingsScroll,
  settingsStyles as styles,
} from '@/components/Settings/settings-shared'
import { DictationReadinessBanner } from '@/components/DictationReadinessBanner'
import {
  isRecommendedSpeechModel,
  speechModelDescription,
  speechModelLabel,
  speechModelMeta,
} from '@/constants/speech-models'
import { useDictationReadiness } from '@/hooks/whisper/use-dictation-readiness'
import { useSharedModelManagement } from '@/hooks/whisper/model-management-context'
import type { useModelManagement } from '@/hooks/whisper/use-model-management'

export function ModelListContent({
  management,
  onSelect,
}: {
  management: ReturnType<typeof useModelManagement>
  onSelect?: () => void
}) {
  const {
    models,
    preferredVariant,
    downloadProgress,
    selectPreferred,
    confirmDownload,
    confirmDelete,
  } = management
  const readiness = useDictationReadiness()

  return (
    <>
      <DictationReadinessBanner readiness={readiness} />
      {models.map((row) => {
        const label = speechModelLabel(row.variant)
        const active = row.ready && preferredVariant === row.variant
        const progress = downloadProgress[row.variant]
        const isDownloading = progress !== undefined
        const metaLine = isDownloading
          ? `Downloading… ${Math.round(progress * 100)}%`
          : speechModelMeta(row.variant)
        const recommended = isRecommendedSpeechModel(row.variant)
        const description = speechModelDescription(row.variant)

        return (
          <View key={row.variant} style={styles.modelRow}>
            <Pressable
              onPress={() => {
                selectPreferred(row.variant)
                onSelect?.()
              }}
              disabled={!row.ready || isDownloading}
              style={[
                styles.modelSelectHit,
                row.ready && !isDownloading ? null : styles.modelSelectDisabled,
                active ? styles.modelSelectActive : null,
              ]}
              accessibilityRole="button"
              accessibilityLabel={`Use ${label} for in-app dictation`}
              accessibilityState={{ selected: active, disabled: !row.ready }}
            >
              <View style={styles.modelInfo}>
                <View style={local.titleRow}>
                  <Text style={styles.modelTitle} selectable>
                    {label}
                  </Text>
                  {recommended ? (
                    <Text style={local.recommended}>Recommended</Text>
                  ) : null}
                </View>
                <Text style={styles.modelMeta} selectable>
                  {metaLine}
                </Text>
                {description ? (
                  <Text style={styles.modelMeta} selectable>
                    {description}
                  </Text>
                ) : null}
                {row.speedNote ? (
                  <Text style={styles.modelMeta} selectable>
                    {row.speedNote}
                  </Text>
                ) : null}
              </View>
              {isDownloading ? (
                <View style={styles.progressTrack}>
                  <View
                    style={[
                      styles.progressFill,
                      {
                        width: `${Math.round(progress * 100)}%` as `${number}%`,
                      },
                    ]}
                  />
                </View>
              ) : null}
            </Pressable>
            <View style={styles.modelCheckWrap}>
              {active ? (
                <SystemIcon
                  name="checkmark.circle.fill"
                  style={styles.modelCheckIcon}
                  tintColor={appColors.foreground}
                />
              ) : null}
            </View>
            {isDownloading ? null : row.ready ? (
              <Pressable
                onPress={() => confirmDelete(row)}
                style={styles.deleteHit}
                accessibilityLabel={`Delete ${label}`}
                accessibilityRole="button"
              >
                <Text style={styles.deleteLabel} selectable>
                  Delete
                </Text>
              </Pressable>
            ) : (
              <Pressable
                onPress={() => confirmDownload(row.variant)}
                style={styles.deleteHit}
                accessibilityLabel={`Download ${label}`}
                accessibilityRole="button"
              >
                <Text style={styles.downloadLabel} selectable>
                  Download
                </Text>
              </Pressable>
            )}
          </View>
        )
      })}
    </>
  )
}

export function ScreenSettingsModels() {
  const management = useSharedModelManagement()

  return (
    <SettingsScroll>
      <SectionCard>
        <Text style={styles.sectionLabel} selectable>
          Speech models
        </Text>
        <ModelListContent management={management} />
      </SectionCard>
    </SettingsScroll>
  )
}

const local = StyleSheet.create({
  titleRow: {
    flexDirection: 'row',
    alignItems: 'center',
    flexWrap: 'wrap',
    gap: 8,
  },
  recommended: {
    fontFamily: appFontFamily.sans,
    fontSize: 11,
    color: appColors.foregroundMuted,
    borderWidth: StyleSheet.hairlineWidth,
    borderColor: appColors.foregroundMuted,
    borderRadius: 6,
    paddingHorizontal: 5,
    paddingVertical: 1,
    overflow: 'hidden',
  },
})
