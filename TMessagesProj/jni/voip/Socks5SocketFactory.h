#pragma once

#include <memory>
#include "rtc_base/socket_factory.h"

namespace tgcalls {
struct Proxy;
std::unique_ptr<webrtc::SocketFactory> CreateSocks5SocketFactory(webrtc::SocketFactory *device, const Proxy &proxy);
} // namespace tgcalls
