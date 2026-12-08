#import "CohereV2Bridge.h"
#import "WavPCMReader.h"
#import <TargetConditionals.h>

// Like cohere.h, crispasr ships cohere_v2.h outside the framework's Headers/
// folder, so it is vendored at vendors/crispasr/include/cohere_v2.h from the
// same tag and reached via the header search path.
#import "cohere_v2.h"

#include <vector>

/// Cohere Transcribe's Raw Transcript is always the clean one; there is no
/// setting for the verbatim mode.
static const char *const kCohereV2Mode = "clean";

@implementation CohereV2Bridge {
    /// Loaded once and held resident, the cache-and-hold pattern of the other
    /// bridges.  The engine frees it on a memory warning.
    struct cohere_v2_context *_ctx;
    dispatch_queue_t _queue;
}

- (instancetype)init {
    self = [super init];
    if (self) {
        _ctx = nullptr;
        _queue = dispatch_queue_create("com.codictate.cohere-v2", DISPATCH_QUEUE_SERIAL);
        self.usesGPU = YES;
    }
    return self;
}

- (BOOL)isLoaded {
    return _ctx != nullptr;
}

- (BOOL)loadModelAtPath:(NSString *)path {
    [self unloadModel];

    struct cohere_v2_context_params cparams = cohere_v2_context_default_params();
    cparams.use_gpu = self.usesGPU;
#if TARGET_OS_SIMULATOR
    // ggml's Metal backend is unreliable under the simulator; force the CPU backend.
    cparams.use_gpu = false;
#endif
    cparams.word_timestamps = false;
    cparams.verbosity = 0;

    struct cohere_v2_context *ctx = cohere_v2_init_from_file(path.UTF8String, cparams);
    if (!ctx) {
        NSLog(@"[CohereV2Bridge] Failed to load model at: %@", path);
        return NO;
    }

    _ctx = ctx;
    NSLog(@"[CohereV2Bridge] Model loaded from: %@ (%@)", path, cparams.use_gpu ? @"Metal requested" : @"CPU");
    return YES;
}

- (void)transcribeWavFile:(NSString *)wavPath
                 language:(NSString *)language
               completion:(void (^)(NSString * _Nullable, NSString * _Nullable))completion {

    if (!_ctx) {
        dispatch_async(dispatch_get_main_queue(), ^{
            completion(nil, @"Cohere Transcribe is not loaded.");
        });
        return;
    }

    struct cohere_v2_context *ctx = _ctx;
    NSString *lang = language.length > 0 ? language : @"auto";

    dispatch_async(_queue, ^{
        NSError *readError = nil;
        std::vector<float> pcm = CodictateReadWavAsPCMF32(wavPath, &readError);

        if (readError || pcm.empty()) {
            NSString *msg = readError.localizedDescription ?: @"Failed to read audio file.";
            dispatch_async(dispatch_get_main_queue(), ^{ completion(nil, msg); });
            return;
        }

        struct cohere_v2_result *result =
            cohere_v2_transcribe_ex(ctx, pcm.data(), (int)pcm.size(), lang.UTF8String, kCohereV2Mode);
        if (!result) {
            dispatch_async(dispatch_get_main_queue(), ^{
                completion(nil, @"Cohere Transcribe failed.");
            });
            return;
        }

        NSString *text = result->text ? [NSString stringWithUTF8String:result->text] : nil;
        cohere_v2_result_free(result);

        NSString *trimmed = [(text ?: @"")
            stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];

        dispatch_async(dispatch_get_main_queue(), ^{
            completion(trimmed.length > 0 ? trimmed : nil, nil);
        });
    });
}

- (void)unloadModel {
    if (_ctx) {
        cohere_v2_free(_ctx);
        _ctx = nullptr;
        NSLog(@"[CohereV2Bridge] Model unloaded.");
    }
}

- (void)dealloc {
    [self unloadModel];
}

@end
