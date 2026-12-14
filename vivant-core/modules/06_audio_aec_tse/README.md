# Module 06 — `audio_aec_tse`
Pipeline CPU (< 12 ms par trame) :
1. Soustraction d'écho neuronal (`DTLN-AEC` ONNX) grâce à `audio.speaker.ref`
2. Vérification d'empreinte vocale (`ECAPA-TDNN` vs `data/user_voiceprint.npy`)
3. Séparation en 2 canaux : `audio.user.clean` vs `audio.ambient`
