#ifndef GAMYHUB_UINPUT_ENGINE_H
#define GAMYHUB_UINPUT_ENGINE_H

#include <cstdint>
#include <mutex>

namespace gamyhub {

class UinputEngine {
public:
    static constexpr int MAX_SLOTS = 10;

    UinputEngine() = default;
    ~UinputEngine();

    // Initialise le périphérique virtuel multitouch /dev/uinput
    bool openDevice(int screenWidth, int screenHeight);
    void closeDevice();
    bool isOpen() const;

    // Actions tactiles multi-touch (Protocol B)
    bool touchDown(int slot, int x, int y);
    bool touchMove(int slot, int x, int y);
    bool touchUp(int slot);
    void releaseAll();

private:
    bool emitEvent(uint16_t type, uint16_t code, int32_t value);
    bool emitSyn();
    int clamp(int val, int minVal, int maxVal) const;

    int fd_ = -1;
    int width_ = 1920;
    int height_ = 1080;
    int nextTrackingId_ = 1;
    int slotTrackingIds_[MAX_SLOTS] = {0};
    mutable std::mutex mutex_;
};

} // namespace gamyhub

#endif // GAMYHUB_UINPUT_ENGINE_H
