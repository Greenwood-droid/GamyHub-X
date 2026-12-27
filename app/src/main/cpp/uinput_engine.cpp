#include "uinput_engine.h"

#include <cstring>
#include <fcntl.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include <unistd.h>

namespace gamyhub {

UinputEngine::~UinputEngine() {
    closeDevice();
}

int UinputEngine::clamp(int val, int minVal, int maxVal) const {
    if (val < minVal) return minVal;
    if (val > maxVal) return maxVal;
    return val;
}

bool UinputEngine::isOpen() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return fd_ >= 0;
}

bool UinputEngine::openDevice(int screenWidth, int screenHeight) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (fd_ >= 0) {
        return true;
    }

    width_ = screenWidth > 0 ? screenWidth : 1920;
    height_ = screenHeight > 0 ? screenHeight : 1080;

    int fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (fd < 0) {
        return false;
    }

    // Configuration des événements supportés (Multi-touch Protocol B)
    ioctl(fd, UI_SET_EVBIT, EV_SYN);
    ioctl(fd, UI_SET_EVBIT, EV_KEY);
    ioctl(fd, UI_SET_KEYBIT, BTN_TOUCH);
    ioctl(fd, UI_SET_EVBIT, EV_ABS);

    ioctl(fd, UI_SET_PROPBIT, INPUT_PROP_DIRECT);

    ioctl(fd, UI_SET_ABSBIT, ABS_MT_SLOT);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_TRACKING_ID);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_POSITION_X);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_POSITION_Y);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_TOUCH_MAJOR);

    auto setupAbs = [fd](uint16_t code, int32_t minVal, int32_t maxVal) {
        struct uinput_abs_setup absSetup {};
        absSetup.code = code;
        absSetup.absinfo.minimum = minVal;
        absSetup.absinfo.maximum = maxVal;
        absSetup.absinfo.resolution = 0;
        ioctl(fd, UI_ABS_SETUP, &absSetup);
    };

    setupAbs(ABS_MT_SLOT, 0, MAX_SLOTS - 1);
    setupAbs(ABS_MT_TRACKING_ID, 0, 65535);
    setupAbs(ABS_MT_POSITION_X, 0, width_ - 1);
    setupAbs(ABS_MT_POSITION_Y, 0, height_ - 1);
    setupAbs(ABS_MT_TOUCH_MAJOR, 0, 255);

    struct uinput_setup usetup {};
    std::memset(&usetup, 0, sizeof(usetup));
    usetup.id.bustype = BUS_VIRTUAL;
    usetup.id.vendor = 0x18D1;
    usetup.id.product = 0x4E42;
    usetup.id.version = 1;
    std::strncpy(usetup.name, "GamyHub X Virtual Touch", UINPUT_MAX_NAME_SIZE - 1);

    if (ioctl(fd, UI_DEV_SETUP, &usetup) < 0) {
        close(fd);
        return false;
    }

    if (ioctl(fd, UI_DEV_CREATE) < 0) {
        close(fd);
        return false;
    }

    fd_ = fd;
    std::memset(slotTrackingIds_, 0, sizeof(slotTrackingIds_));
    nextTrackingId_ = 1;
    return true;
}

void UinputEngine::closeDevice() {
    std::lock_guard<std::mutex> lock(mutex_);
    if (fd_ >= 0) {
        for (int i = 0; i < MAX_SLOTS; ++i) {
            if (slotTrackingIds_[i] > 0) {
                emitEvent(EV_ABS, ABS_MT_SLOT, i);
                emitEvent(EV_ABS, ABS_MT_TRACKING_ID, -1);
                slotTrackingIds_[i] = 0;
            }
        }
        emitEvent(EV_KEY, BTN_TOUCH, 0);
        emitSyn();
        ioctl(fd_, UI_DEV_DESTROY);
        close(fd_);
        fd_ = -1;
    }
}

bool UinputEngine::emitEvent(uint16_t type, uint16_t code, int32_t value) {
    if (fd_ < 0) return false;
    struct input_event ev {};
    ev.type = type;
    ev.code = code;
    ev.value = value;
    ssize_t written = write(fd_, &ev, sizeof(ev));
    return written == static_cast<ssize_t>(sizeof(ev));
}

bool UinputEngine::emitSyn() {
    return emitEvent(EV_SYN, SYN_REPORT, 0);
}

bool UinputEngine::touchDown(int slot, int x, int y) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (fd_ < 0 || slot < 0 || slot >= MAX_SLOTS) return false;

    int activeCount = 0;
    for (int i = 0; i < MAX_SLOTS; ++i) {
        if (slotTrackingIds_[i] > 0) activeCount++;
    }

    int trackingId = nextTrackingId_++;
    if (nextTrackingId_ > 65000) nextTrackingId_ = 1;
    slotTrackingIds_[slot] = trackingId;

    int cx = clamp(x, 0, width_ - 1);
    int cy = clamp(y, 0, height_ - 1);

    bool ok = true;
    ok &= emitEvent(EV_ABS, ABS_MT_SLOT, slot);
    ok &= emitEvent(EV_ABS, ABS_MT_TRACKING_ID, trackingId);
    ok &= emitEvent(EV_ABS, ABS_MT_POSITION_X, cx);
    ok &= emitEvent(EV_ABS, ABS_MT_POSITION_Y, cy);
    ok &= emitEvent(EV_ABS, ABS_MT_TOUCH_MAJOR, 10);
    if (activeCount == 0) {
        ok &= emitEvent(EV_KEY, BTN_TOUCH, 1);
    }
    ok &= emitSyn();
    return ok;
}

bool UinputEngine::touchMove(int slot, int x, int y) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (fd_ < 0 || slot < 0 || slot >= MAX_SLOTS || slotTrackingIds_[slot] <= 0) {
        return false;
    }

    int cx = clamp(x, 0, width_ - 1);
    int cy = clamp(y, 0, height_ - 1);

    bool ok = true;
    ok &= emitEvent(EV_ABS, ABS_MT_SLOT, slot);
    ok &= emitEvent(EV_ABS, ABS_MT_POSITION_X, cx);
    ok &= emitEvent(EV_ABS, ABS_MT_POSITION_Y, cy);
    ok &= emitSyn();
    return ok;
}

bool UinputEngine::touchUp(int slot) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (fd_ < 0 || slot < 0 || slot >= MAX_SLOTS || slotTrackingIds_[slot] <= 0) {
        return false;
    }

    slotTrackingIds_[slot] = 0;

    int remaining = 0;
    for (int i = 0; i < MAX_SLOTS; ++i) {
        if (slotTrackingIds_[i] > 0) remaining++;
    }

    bool ok = true;
    ok &= emitEvent(EV_ABS, ABS_MT_SLOT, slot);
    ok &= emitEvent(EV_ABS, ABS_MT_TRACKING_ID, -1);
    if (remaining == 0) {
        ok &= emitEvent(EV_KEY, BTN_TOUCH, 0);
    }
    ok &= emitSyn();
    return ok;
}

void UinputEngine::releaseAll() {
    std::lock_guard<std::mutex> lock(mutex_);
    if (fd_ < 0) return;

    bool changed = false;
    for (int i = 0; i < MAX_SLOTS; ++i) {
        if (slotTrackingIds_[i] > 0) {
            emitEvent(EV_ABS, ABS_MT_SLOT, i);
            emitEvent(EV_ABS, ABS_MT_TRACKING_ID, -1);
            slotTrackingIds_[i] = 0;
            changed = true;
        }
    }
    if (changed) {
        emitEvent(EV_KEY, BTN_TOUCH, 0);
        emitSyn();
    }
}

} // namespace gamyhub
