package com.lumen.common.chat.service.audio;

import jakarta.validation.Valid;
import com.lumen.common.chat.entity.audio.AudioContext;
import com.lumen.common.chat.entity.media.MediaGenerationResponse;

/**
 * Public text-to-speech service.
 */
public interface IAudioGenerationService {

    MediaGenerationResponse generateSpeech(@Valid AudioContext audioContext);

    String getProviderName();
}
