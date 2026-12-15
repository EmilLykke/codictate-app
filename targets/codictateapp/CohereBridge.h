#import <Foundation/Foundation.h>

NS_ASSUME_NONNULL_BEGIN

/// Thin Objective-C wrapper around the cohere C API that the crispasr ASR
/// Harness exports.  crispasr's cohere backend is the only runtime that can read
/// the Danish hviske GGUF weights; whisper.cpp and llama.cpp cannot read them at
/// all.  Load a model, transcribe a recording slice by slice, then free the
/// model.  All heavy work runs on a serial background queue; the
/// completion handler is called on the main queue.
@interface CohereBridge : NSObject

/// Returns YES if a model is currently loaded.
@property (nonatomic, readonly) BOOL isLoaded;

/// YES (default, the Host's setting): the next load asks crispasr for Metal. NO: CPU only.
/// Never Metal under the simulator. The Dictation AU turns it off after a Metal fault.
@property (atomic) BOOL usesGPU;

/// Load the GGUF model at the given file-system path.
/// Returns YES on success.
- (BOOL)loadModelAtPath:(NSString *)path;

/// Transcribe one slice of 16-kHz mono float PCM: `range` counts samples (floats) in
/// `samples`.  CohereEngine cuts the recording (AudioSlicer) and calls this once per slice,
/// never with the whole recording.
/// @param language ISO-639-1 code, e.g. "da".  Not nullable on purpose: upstream
///                 autodetect is unimplemented, so NULL would silently produce a
///                 wrong-language transcript rather than an error.
/// @param completion  Called on the main queue with the trimmed transcript ("" when nothing
///                    was heard, or when it is not valid UTF-8), or nil and an error string.
- (void)transcribeSamples:(NSData *)samples
                    range:(NSRange)range
                 language:(NSString *)language
               completion:(void (^)(NSString * _Nullable transcript,
                                    NSString * _Nullable errorMessage))completion;

/// Reads a WAV as 16 kHz mono float32 PCM (WavPCMReader), packed as `float`s.
+ (nullable NSData *)readWavAsPCMF32AtPath:(NSString *)path error:(NSError **)error;

/// Release the loaded model and free all native memory.
- (void)unloadModel;

@end

NS_ASSUME_NONNULL_END
