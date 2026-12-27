#include "evdev_monitor.h"

#include <cerrno>
#include <cstring>
#include <dirent.h>
#include <fcntl.h>
#include <linux/input.h>
#include <poll.h>
#include <string>
#include <unistd.h>

namespace gamyhub {

EvdevMonitor::~EvdevMonitor() {
    stop();
}

bool EvdevMonitor::testBit(const uint8_t* bits, int bit) {
    return (bits[bit / 8] & (1U << (bit % 8))) != 0;
}

bool EvdevMonitor::isOurVirtualDevice(int fd) {
    char name[256] = {0};
    if (ioctl(fd, EVIOCGNAME(sizeof(name) - 1), name) < 0) {
        return false;
    }
    return std::strstr(name, "GamyHub X") != nullptr;
}

void EvdevMonitor::scanDevices() {
    DIR* dir = opendir("/dev/input");
    if (!dir) return;

    struct dirent* entry = nullptr;
    while ((entry = readdir(dir)) != nullptr) {
        if (std::strncmp(entry->d_name, "event", 5) != 0) continue;

        std::string path = std::string("/dev/input/") + entry->d_name;
        int fd = open(path.c_str(), O_RDONLY | O_NONBLOCK);
        if (fd < 0) continue;

        if (isOurVirtualDevice(fd)) {
            close(fd);
            continue;
        }

        uint8_t evBits[(EV_MAX / 8) + 1] = {0};
        uint8_t keyBits[(KEY_MAX / 8) + 1] = {0};
        uint8_t relBits[(REL_MAX / 8) + 1] = {0};
        uint8_t absBits[(ABS_MAX / 8) + 1] = {0};

        if (ioctl(fd, EVIOCGBIT(0, sizeof(evBits)), evBits) < 0) {
            close(fd);
            continue;
        }

        bool hasKey = testBit(evBits, EV_KEY);
        bool hasRel = testBit(evBits, EV_REL);
        bool hasAbs = testBit(evBits, EV_ABS);

        bool isKeyboard = false;
        bool isMouseRel = false;
        bool isTouchpadAbs = false;

        if (hasKey) {
            ioctl(fd, EVIOCGBIT(EV_KEY, sizeof(keyBits)), keyBits);
            // Un clavier possède au moins KEY_A et KEY_SPACE et KEY_ENTER
            if (testBit(keyBits, KEY_A) && testBit(keyBits, KEY_SPACE) && testBit(keyBits, KEY_ENTER)) {
                isKeyboard = true;
            }
        }

        if (hasRel) {
            ioctl(fd, EVIOCGBIT(EV_REL, sizeof(relBits)), relBits);
            if (testBit(relBits, REL_X) && testBit(relBits, REL_Y)) {
                isMouseRel = true;
            }
        }

        if (hasAbs && hasKey && !isMouseRel) {
            ioctl(fd, EVIOCGBIT(EV_ABS, sizeof(absBits)), absBits);
            // Touchpad laptop : axes MT ou X/Y + BTN_TOOL_FINGER ou BTN_LEFT
            bool hasMtXY = testBit(absBits, ABS_MT_POSITION_X) && testBit(absBits, ABS_MT_POSITION_Y);
            bool hasPadBtn = testBit(keyBits, BTN_TOOL_FINGER) || testBit(keyBits, BTN_LEFT);
            if (hasMtXY && hasPadBtn) {
                isTouchpadAbs = true;
            }
        }

        if (isKeyboard || isMouseRel || isTouchpadAbs) {
            InputFd dev {};
            dev.fd = fd;
            dev.isKeyboard = isKeyboard;
            dev.isMouseRel = isMouseRel;
            dev.isTouchpadAbs = isTouchpadAbs;
            devices_.push_back(dev);
        } else {
            close(fd);
        }
    }

    closedir(dir);
}

bool EvdevMonitor::start(KeyCallback onKey, RelCallback onRel, BtnCallback onBtn) {
    if (running_.load()) return true;

    onKey_ = std::move(onKey);
    onRel_ = std::move(onRel);
    onBtn_ = std::move(onBtn);

    devices_.clear();
    scanDevices();
    if (devices_.empty()) {
        return false;
    }

    running_.store(true);
    grabDirty_.store(true);
    worker_ = std::thread(&EvdevMonitor::workerLoop, this);
    return true;
}

void EvdevMonitor::stop() {
    if (!running_.load()) return;
    running_.store(false);
    if (worker_.joinable()) {
        worker_.join();
    }
    for (auto& d : devices_) {
        if (d.grabbed) {
            ioctl(d.fd, EVIOCGRAB, 0);
            d.grabbed = false;
        }
        if (d.fd >= 0) {
            close(d.fd);
            d.fd = -1;
        }
    }
    devices_.clear();
}

void EvdevMonitor::setGrabState(bool grabKeyboard, bool grabPointer) {
    wantGrabKeyboard_.store(grabKeyboard);
    wantGrabPointer_.store(grabPointer);
    std::lock_guard<std::mutex> lock(mutex_);
    updateGrabsLocked();
    grabDirty_.store(false);
}

void EvdevMonitor::updateGrabsLocked() {
    const bool gk = wantGrabKeyboard_.load();
    const bool gp = wantGrabPointer_.load();

    for (auto& d : devices_) {
        bool want = false;
        if (d.isKeyboard && gk) want = true;
        if ((d.isMouseRel || d.isTouchpadAbs) && gp) want = true;

        if (want != d.grabbed) {
            if (ioctl(d.fd, EVIOCGRAB, want ? 1 : 0) == 0) {
                d.grabbed = want;
            }
            if (!want) {
                d.hasLastAbs = false;
            }
        }
    }
}

void EvdevMonitor::workerLoop() {
    std::vector<struct pollfd> pfds;
    pfds.reserve(devices_.size());
    for (const auto& d : devices_) {
        struct pollfd p {};
        p.fd = d.fd;
        p.events = POLLIN;
        pfds.push_back(p);
    }

    while (running_.load()) {
        if (grabDirty_.exchange(false)) {
            std::lock_guard<std::mutex> lock(mutex_);
            updateGrabsLocked();
        }

        int ret = poll(pfds.data(), static_cast<nfds_t>(pfds.size()), 40);
        if (ret <= 0) continue;

        for (size_t i = 0; i < devices_.size(); ++i) {
            if (!(pfds[i].revents & POLLIN)) continue;
            auto& dev = devices_[i];

            struct input_event events[64];
            ssize_t n = read(dev.fd, events, sizeof(events));
            if (n <= 0) continue;

            int count = static_cast<int>(n / sizeof(struct input_event));
            int frameDx = 0;
            int frameDy = 0;
            int curAbsX = dev.lastAbsX;
            int curAbsY = dev.lastAbsY;
            bool absUpdated = false;

            for (int j = 0; j < count; ++j) {
                const auto& ev = events[j];
                if (ev.type == EV_KEY) {
                    if (ev.code == BTN_LEFT || ev.code == BTN_RIGHT || ev.code == BTN_MIDDLE) {
                        if (onBtn_) onBtn_(ev.code, ev.value);
                    } else if (ev.code == BTN_TOUCH && dev.isTouchpadAbs && ev.value == 0) {
                        dev.hasLastAbs = false;
                    } else if (ev.value == 0 || ev.value == 1) {
                        if (onKey_) onKey_(ev.code, ev.value);
                    }
                } else if (ev.type == EV_REL && dev.isMouseRel) {
                    if (ev.code == REL_X) frameDx += ev.value;
                    else if (ev.code == REL_Y) frameDy += ev.value;
                } else if (ev.type == EV_ABS && dev.isTouchpadAbs) {
                    if (ev.code == ABS_MT_POSITION_X) {
                        curAbsX = ev.value;
                        absUpdated = true;
                    } else if (ev.code == ABS_MT_POSITION_Y) {
                        curAbsY = ev.value;
                        absUpdated = true;
                    } else if (ev.code == ABS_MT_TRACKING_ID && ev.value == -1) {
                        dev.hasLastAbs = false;
                    }
                } else if (ev.type == EV_SYN && ev.code == SYN_REPORT) {
                    if (absUpdated && dev.isTouchpadAbs) {
                        if (dev.hasLastAbs) {
                            frameDx += (curAbsX - dev.lastAbsX);
                            frameDy += (curAbsY - dev.lastAbsY);
                        }
                        dev.lastAbsX = curAbsX;
                        dev.lastAbsY = curAbsY;
                        dev.hasLastAbs = true;
                        absUpdated = false;
                    }
                    if ((frameDx != 0 || frameDy != 0) && onRel_) {
                        onRel_(frameDx, frameDy);
                    }
                    frameDx = 0;
                    frameDy = 0;
                }
            }

            if ((frameDx != 0 || frameDy != 0) && onRel_) {
                onRel_(frameDx, frameDy);
            }
        }
    }
}

} // namespace gamyhub
