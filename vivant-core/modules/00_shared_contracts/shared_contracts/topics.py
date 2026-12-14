from enum import StrEnum


class Topic(StrEnum):
    SYS_HEARTBEAT = "sys.heartbeat"
    SYS_SHUTDOWN = "sys.shutdown"
    GOV_TIER_CHANGE = "gov.tier_change"
    GOV_METRICS = "gov.metrics"
    CLOCK_STATE = "clock.state"

    AUDIO_MIC_RAW = "audio.mic.raw"
    AUDIO_SPEAKER_REF = "audio.speaker.ref"
    AUDIO_USER_CLEAN = "audio.user.clean"
    AUDIO_AMBIENT = "audio.ambient"
    AUDIO_PROSODY_IN = "audio.prosody.in"
    AUDIO_TRANSCRIPT = "audio.transcript"
    AUDIO_AI_OUT = "audio.ai.out"

    VOICE_TURN_STATE = "voice.turn_state"

    BRAIN_STIMULUS = "brain.stimulus"
    BRAIN_HOMEOSTASIS = "brain.homeostasis"
    BRAIN_TOM_STATE = "brain.tom_state"
    BRAIN_INTENT = "brain.intent"
