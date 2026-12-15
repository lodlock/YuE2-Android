// yue2_ending.h: what happens to the end of a song the length cap cut (ours, MIT).
//
// yue2.cpp's duration is a cap: the model ends a song with its end token, and when the cap comes
// first the audio stops mid-phrase. A cut song gets a raised-cosine fade over its last seconds
// instead (the shorter of fade_s and a quarter of the song), so it ends rather than stops.
// The audio is planar stereo, all left samples then all right, as yue2.cpp's VAE writes it.
#pragma once
#include <cmath>

// Returns the seconds faded (0 when the song is too short to touch).
inline double yue2_fade_tail(float * audio, int T_audio, int sample_rate, double fade_s) {
    int n = (int) (fade_s * sample_rate);
    if (n > T_audio / 4) n = T_audio / 4;
    if (n < 2) return 0.0;
    const int start = T_audio - n;
    for (int c = 0; c < 2; c++) {
        float * x = audio + (size_t) c * T_audio + start;
        for (int i = 0; i < n; i++) {
            const double g = 0.5 * (1.0 + std::cos(M_PI * (double) i / (double) (n - 1)));
            x[i] = (float) (x[i] * g);
        }
    }
    return (double) n / sample_rate;
}
