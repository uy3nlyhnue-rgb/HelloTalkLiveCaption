package com.hellotalk.livecaption.audio

enum class AudioSourceMode(val title: String, val description: String) {
    REMOTE_SUBMIX(
        "Bluetooth / Hệ thống (Root)",
        "Bắt trực tiếp luồng phát ra tai nghe Bluetooth hoặc loa trong HelloTalk qua REMOTE_SUBMIX"
    ),
    MIC_FALLBACK(
        "Microphone (Loa ngoài)",
        "Thu âm qua mic máy khi mở loa ngoài (không cần quyền hệ thống)"
    )
}
