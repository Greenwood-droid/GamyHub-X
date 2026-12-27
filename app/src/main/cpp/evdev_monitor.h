#ifndef GAMYHUB_EVDEV_MONITOR_H
#define GAMYHUB_EVDEV_MONITOR_H

#include <atomic>
#include <cstdint>
#include <functional>
#include <mutex>
#include <thread>
#include <vector>

namespace gamyhub {

struct InputFd {
    int fd = -1;
    bool isKeyboard = false;
    bool isMouseRel = false;
    bool isTouchpadAbs = false;
    bool grabbed = false;
    bool hasLastAbs = false;
    int lastAbsX = 0;
    int lastAbsY = 0;
};

class EvdevMonitor {
public:
    using KeyCallback = std::function<void(int linuxCode, int value)>;
    using RelCallback = std::function<void(int dx, int dy)>;
    using BtnCallback = std::function<void(int linuxBtn, int value)>;

    EvdevMonitor() = default;
    ~EvdevMonitor();

    bool start(KeyCallback onKey, RelCallback onRel, BtnCallback onBtn);
    void stop();
    bool isRunning() const { return running_.load(); }

    // Contrôle dynamique de EVIOCGRAB :
    // - grabKeyboard : true quand le mapper est ACTIF (false en Pause pour taper du texte)
    // - grabPointer  : true quand le mode AIM est ACTIF (false pour le curseur libre)
    void setGrabState(bool grabKeyboard, bool grabPointer);

    int openDeviceCount() const { return static_cast<int>(devices_.size()); }

private:
    void scanDevices();
    void workerLoop();
    void updateGrabsLocked();
    static bool testBit(const uint8_t* bits, int bit);
    static bool isOurVirtualDevice(int fd);

    std::vector<InputFd> devices_;
    std::mutex mutex_;
    std::thread worker_;
    std::atomic<bool> running_{false};
    std::atomic<bool> wantGrabKeyboard_{false};
    std::atomic<bool> wantGrabPointer_{false};
    std::atomic<bool> grabDirty_{false};

    KeyCallback onKey_;
    RelCallback onRel_;
    BtnCallback onBtn_;
};

} // namespace gamyhub

#endif // GAMYHUB_EVDEV_MONITOR_H
