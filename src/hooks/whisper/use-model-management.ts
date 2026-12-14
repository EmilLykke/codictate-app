import { useCallback, useEffect, useState } from 'react'
import { Alert, AppState } from 'react-native'
import * as Haptics from 'expo-haptics'
import {
  deleteModel,
  ensureModel,
  getPreferredModel,
  listModels,
  onModelDownloadEnded,
  onModelProgress,
  onPreferredModelChange,
  setPreferredModel,
  type ModelInfo,
  type ModelVariant,
} from 'codictate-dictation'
import { speechModelLabel, speechModelSizeMb } from '@/constants/speech-models'

export function useModelManagement() {
  const [models, setModels] = useState<ModelInfo[]>([])
  const [preferredVariant, setPreferredVariant] = useState<ModelVariant>('base')
  const [downloadProgress, setDownloadProgress] = useState<
    Partial<Record<ModelVariant, number>>
  >({})

  const refresh = useCallback(() => {
    void Promise.all([listModels(), getPreferredModel()]).then(
      ([list, pref]) => {
        setModels(list)
        setPreferredVariant(pref)
        // A download that runs on while the app was away (Android reports it) shows
        // its true progress at once rather than none until its next event.
        setDownloadProgress((prev) => {
          let next = prev
          for (const m of list) {
            if (m.downloading && typeof m.progress === 'number') {
              next = {
                ...next,
                [m.variant]: Math.max(prev[m.variant] ?? 0, m.progress),
              }
            }
          }
          return next
        })
      }
    )
  }, [])

  // Progress arrives for every download, including ones started from the home
  // screen, so the end of every download clears it too.
  useEffect(() => {
    const progressSub = onModelProgress((e) => {
      setDownloadProgress((prev) => ({ ...prev, [e.variant]: e.progress }))
    })
    const endedSub = onModelDownloadEnded((e) => {
      clearDownloadProgress(e.variant)
      refresh()
    })
    return () => {
      progressSub.remove()
      endedSub.remove()
    }
  }, [refresh])

  // The keyboard's model switcher writes the Speech Model too: re-read it when the
  // Host reports the change, and on every foreground, because a suspended app misses
  // that report.
  useEffect(() => {
    refresh()
    const changeSub = onPreferredModelChange(refresh)
    const appStateSub = AppState.addEventListener('change', (next) => {
      if (next === 'active') refresh()
    })
    return () => {
      changeSub.remove()
      appStateSub.remove()
    }
  }, [refresh])

  const clearDownloadProgress = (variant: ModelVariant) => {
    setDownloadProgress((prev) => {
      const next = { ...prev }
      delete next[variant]
      return next
    })
  }

  const startDownload = useCallback(
    (variant: ModelVariant) => {
      setDownloadProgress((prev) => ({ ...prev, [variant]: 0 }))
      void ensureModel(variant)
        .then(async () => {
          clearDownloadProgress(variant)
          await Haptics.notificationAsync(
            Haptics.NotificationFeedbackType.Success
          )
          refresh()
        })
        .catch((error: unknown) => {
          clearDownloadProgress(variant)
          const message =
            error instanceof Error
              ? error.message
              : 'Model download failed. Check your connection and try again.'
          Alert.alert('Download failed', message)
        })
    },
    [refresh]
  )

  const confirmDownload = useCallback(
    (variant: ModelVariant) => {
      const label = speechModelLabel(variant)
      Alert.alert(
        'Download model?',
        `Download ${label} now? Requires Wi-Fi and ~${speechModelSizeMb(variant)} MB.`,
        [
          { text: 'Cancel', style: 'cancel' },
          { text: 'Download', onPress: () => startDownload(variant) },
        ]
      )
    },
    [startDownload]
  )

  const confirmDelete = useCallback(
    (row: ModelInfo) => {
      const label = speechModelLabel(row.variant)
      Alert.alert(
        'Delete model file?',
        `Remove ${label} from this device? It will download again when needed.`,
        [
          { text: 'Cancel', style: 'cancel' },
          {
            text: 'Delete',
            style: 'destructive',
            onPress: () => {
              void (async () => {
                const wasPreferred = preferredVariant === row.variant
                try {
                  await deleteModel(row.variant)
                  if (wasPreferred) {
                    const listAfter = await listModels()
                    const next = listAfter.find((m) => m.ready)?.variant
                    if (next) await setPreferredModel(next)
                  }
                  await Haptics.notificationAsync(
                    Haptics.NotificationFeedbackType.Success
                  )
                } finally {
                  refresh()
                }
              })()
            },
          },
        ]
      )
    },
    [preferredVariant, refresh]
  )

  const selectPreferred = useCallback(
    (variant: ModelVariant) => {
      const row = models.find((m) => m.variant === variant)
      if (!row?.ready) return
      void Haptics.selectionAsync()
      void setPreferredModel(variant).then(() => setPreferredVariant(variant))
    },
    [models]
  )

  return {
    models,
    preferredVariant,
    downloadProgress,
    refresh,
    startDownload,
    confirmDownload,
    confirmDelete,
    selectPreferred,
  }
}
