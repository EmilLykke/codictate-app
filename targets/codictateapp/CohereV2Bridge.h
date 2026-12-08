#import <Foundation/Foundation.h>

NS_ASSUME_NONNULL_BEGIN

/// Thin Objective-C wrapper around the cohere_v2 C API that the crispasr ASR
/// Harness exports: the backend that runs Cohere Labs' Transcribe 2 weights
/// (the Speech Engine Cohere Transcribe).  Not CohereBridge: that one is
/// crispasr's older cohere backend, which runs hviske and cannot read these
/// GGUFs.  Same shape as CohereBridge: load a model, transcribe a WAV file,
/// then free the model.  All heavy work runs on a serial background queue; the
/// completion handler is called on the main queue.
@interface CohereV2Bridge : NSObject

/// Returns YES if a model is currently loaded.
@property (nonatomic, readonly) BOOL isLoaded;

/// YES (default, the Host's setting): the next load asks crispasr for Metal. NO: CPU only.
/// Never Metal under the simulator. The Dictation AU turns it off after a Metal fault.
@property (atomic) BOOL usesGPU;

/// Load the GGUF model at the given file-system path.
/// Returns YES on success.
- (BOOL)loadModelAtPath:(NSString *)path;

/// Transcribe a 16-kHz mono PCM WAV file, always in the clean transcript mode
/// (no fillers, false starts or repetitions).
/// @param wavPath  Absolute path to the WAV file.
/// @param language One of the model's language codes ("en", "zh", ...) or "auto",
///                 which lets the model detect among them.
/// @param completion  Called on the main queue with the transcript (or nil when
///                    nothing was heard or on error) and an optional error string.
- (void)transcribeWavFile:(NSString *)wavPath
                 language:(NSString *)language
               completion:(void (^)(NSString * _Nullable transcript,
                                    NSString * _Nullable errorMessage))completion;

/// Release the loaded model and free all native memory.
- (void)unloadModel;

@end

NS_ASSUME_NONNULL_END
