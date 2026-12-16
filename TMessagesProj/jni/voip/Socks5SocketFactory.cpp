#include "Socks5SocketFactory.h"
#include "Socks5Handshake.h"
#include "tgcalls/Instance.h"
#include "tgnet/NetworkAddressPolicy.h"
#include "rtc_base/async_dns_resolver.h"
#include "rtc_base/socket_adapters.h"

namespace webrtc {
namespace {
class AsyncSocksProxySocket : public BufferedReadAdapter {
 public:
  AsyncSocksProxySocket(Socket* socket, const SocketAddress& proxy,
                       absl::string_view username, const std::string& password);
  ~AsyncSocksProxySocket() override;
  int Connect(const SocketAddress& address) override;
  SocketAddress GetRemoteAddress() const override;
  ConnState GetState() const override;
  int Close() override;
  int Listen(int) override { SetError(EOPNOTSUPP); return -1; }
  Socket *Accept(SocketAddress *) override { SetError(EOPNOTSUPP); return nullptr; }

 protected:
  void OnConnectEvent(Socket* socket) override;
  void OnWriteEvent(Socket* socket) override;
  void OnCloseEvent(Socket* socket, int error) override;
  void ProcessInput(char* data, size_t* len) override;

 private:
  bool FlushHandshake();
  void Fail();
  SocketAddress proxy_, destination_;
  std::string user_;
  std::string password_;
  std::unique_ptr<Socks5Handshake> handshake_;
  std::unique_ptr<webrtc::AsyncDnsResolver> ipv4_resolver_;
  bool resolving_ipv4_ = false;
  std::shared_ptr<bool> alive_ = std::make_shared<bool>(true);
};

AsyncSocksProxySocket::AsyncSocksProxySocket(
    Socket* socket, const SocketAddress& proxy, absl::string_view username,
    const std::string& password)
    : BufferedReadAdapter(socket, 1024), proxy_(proxy), user_(username),
      password_(password) {}

AsyncSocksProxySocket::~AsyncSocksProxySocket() { *alive_ = false; }

int AsyncSocksProxySocket::Connect(const SocketAddress& address) {
  destination_ = address;
  if (!tgnet::ipv6Enabled()) {
    if (address.family() == AF_INET6) { SetError(EAFNOSUPPORT); return -1; }
    if (address.IsUnresolvedIP()) {
      // Sending a domain to SOCKS would let the server choose IPv6. Resolve
      // locally to IPv4 first, while retaining proxy CONNECT for the socket.
      resolving_ipv4_ = true;
      ipv4_resolver_ = std::make_unique<webrtc::AsyncDnsResolver>();
      auto alive = alive_;
      ipv4_resolver_->Start(address, AF_INET, [this, alive] {
        if (!*alive) return;
        SocketAddress resolved;
        resolving_ipv4_ = false;
        if (!ipv4_resolver_->result().GetResolvedAddress(AF_INET, &resolved)) {
          Fail();
          return;
        }
        if (Connect(resolved) < 0) Fail();
      });
      return 0;
    }
  }
  std::vector<uint8_t> encoded;
  if (address.IsUnresolvedIP()) {
    const auto& host = address.hostname();
    if (host.empty() || host.size() > 255) { SetError(EACCES); return -1; }
    encoded = {3, static_cast<uint8_t>(host.size())};
    encoded.insert(encoded.end(), host.begin(), host.end());
  } else if (address.family() == AF_INET) {
    const auto ip = address.ipaddr().ipv4_address();
    const auto* bytes = reinterpret_cast<const uint8_t*>(&ip);
    encoded = {1};
    encoded.insert(encoded.end(), bytes, bytes + 4);
  } else if (address.family() == AF_INET6) {
    const auto ip = address.ipaddr().ipv6_address();
    const auto* bytes = reinterpret_cast<const uint8_t*>(&ip);
    encoded = {4};
    encoded.insert(encoded.end(), bytes, bytes + 16);
  }
  handshake_ = std::make_unique<Socks5Handshake>(std::move(encoded), address.port(), user_, password_);
  if (handshake_->failed()) { SetError(EACCES); return -1; }
  BufferInput(true);
  // Always dial the proxy, never the destination, including authentication failure.
  const int result = BufferedReadAdapter::Connect(proxy_);
  if (result < 0) handshake_.reset();
  return result;
}

SocketAddress AsyncSocksProxySocket::GetRemoteAddress() const { return destination_; }

Socket::ConnState AsyncSocksProxySocket::GetState() const {
  if (resolving_ipv4_) return CS_CONNECTING;
  if (!handshake_ || handshake_->failed()) return CS_CLOSED;
  return handshake_->connected() ? CS_CONNECTED : CS_CONNECTING;
}

int AsyncSocksProxySocket::Close() {
  ipv4_resolver_.reset();
  resolving_ipv4_ = false;
  handshake_.reset();
  BufferInput(true);
  return BufferedReadAdapter::Close();
}

void AsyncSocksProxySocket::Fail() {
  Close();
  SetError(EACCES);
  NotifyCloseEvent(this, EACCES);
}

bool AsyncSocksProxySocket::FlushHandshake() {
  while (handshake_ && handshake_->pending_size()) {
    const int sent = DirectSend(handshake_->pending_data(), handshake_->pending_size());
    if (sent < 0 && (GetError() == EWOULDBLOCK || GetError() == EINPROGRESS)) return true;
    if (sent <= 0) { Fail(); return false; }
    handshake_->Sent(static_cast<size_t>(sent));
    if (handshake_->failed()) { Fail(); return false; }
  }
  return true;
}

void AsyncSocksProxySocket::OnConnectEvent(Socket*) { FlushHandshake(); }

void AsyncSocksProxySocket::OnWriteEvent(Socket* socket) {
  if (handshake_ && handshake_->connected()) BufferedReadAdapter::OnWriteEvent(socket);
  else FlushHandshake();
}

void AsyncSocksProxySocket::OnCloseEvent(Socket* socket, int error) {
  handshake_.reset();
  BufferInput(true);
  BufferedReadAdapter::OnCloseEvent(socket, error);
}

void AsyncSocksProxySocket::ProcessInput(char* data, size_t* len) {
  if (!handshake_) return;
  const size_t consumed = handshake_->Receive(reinterpret_cast<const uint8_t*>(data), *len);
  if (handshake_->failed()) { Fail(); return; }
  *len -= consumed;
  memmove(data, data + consumed, *len);
  if (!FlushHandshake()) return;
  if (!handshake_->connected()) return;
  const bool remainder = *len != 0;
  BufferInput(false);
  auto alive = alive_;
  NotifyConnectEvent(this);
  // A connection callback may destroy or close the adapter.
  if (*alive && remainder && GetState() == CS_CONNECTED) NotifyReadEvent(this);
}

} // namespace
} // namespace webrtc

namespace tgcalls {
namespace {
class Socks5SocketFactory final : public webrtc::SocketFactory {
public:
    Socks5SocketFactory(webrtc::SocketFactory *device, const Proxy &proxy)
        : device_(device), proxy_(proxy) {}

    webrtc::Socket *CreateSocket(int family, int type) override {
        if (type != SOCK_STREAM || proxy_.protocol != Proxy::Protocol::Socks5) return nullptr;
        auto socket = device_->Create(family, type);
        if (!socket) return nullptr;
        return new webrtc::AsyncSocksProxySocket(socket.release(),
            webrtc::SocketAddress(proxy_.host, proxy_.port), proxy_.login, proxy_.password);
    }

private:
    webrtc::SocketFactory *device_;
    Proxy proxy_;
};
} // namespace

std::unique_ptr<webrtc::SocketFactory> CreateSocks5SocketFactory(webrtc::SocketFactory *device, const Proxy &proxy) {
    return std::make_unique<Socks5SocketFactory>(device, proxy);
}
} // namespace tgcalls
