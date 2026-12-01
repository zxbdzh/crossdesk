/*
 * @Author: DI JUNKUN
 * @Date: 2025-11-11
 * Copyright (c) 2025 by DI JUNKUN, All Rights Reserved.
 */

#include "version_checker.h"

#include <httplib.h>
#include <nlohmann/json.hpp>

#include "rd_log.h"
#include "linux_update_download.h"
#include "updater/update_origins.h"
#ifndef __OHOS__
#include "updater/update_core.h"
#include "updater/update_platform.h"
#endif

#include <cstdlib>
#include <filesystem>
#include <string>
#include <vector>

namespace crossdesk {

namespace {

void LogHttpError(const httplib::Result& result) {
  LOG_WARN("Failed to fetch version.json: error={}, message={}",
           static_cast<int>(result.error()), httplib::to_string(result.error()));
#ifdef CPPHTTPLIB_OPENSSL_SUPPORT
  LOG_WARN("version.json SSL error={}, OpenSSL error={}", result.ssl_error(),
           result.ssl_openssl_error());
#endif
}

#if defined(CPPHTTPLIB_OPENSSL_SUPPORT) && defined(__linux__)
bool PathExists(const std::string& path) {
  if (path.empty()) {
    return false;
  }

  std::error_code ec;
  return std::filesystem::exists(path, ec);
}

std::string GetEnvPathIfExists(const char* key) {
  const char* value = std::getenv(key);
  if (!value) {
    return "";
  }

  const std::string path = value;
  return PathExists(path) ? path : "";
}

std::string FindFirstExistingPath(
    const std::vector<std::string>& candidates) {
  for (const auto& candidate : candidates) {
    if (PathExists(candidate)) {
      return candidate;
    }
  }
  return "";
}

void ConfigureLinuxCaCerts(httplib::Client* cli) {
  const std::string ca_file = [&]() {
    const std::string env_path = GetEnvPathIfExists("SSL_CERT_FILE");
    if (!env_path.empty()) {
      return env_path;
    }

    return FindFirstExistingPath({
        "/etc/ssl/certs/ca-certificates.crt",
        "/etc/pki/tls/certs/ca-bundle.crt",
        "/etc/ssl/cert.pem",
        "/etc/pki/ca-trust/extracted/pem/tls-ca-bundle.pem",
    });
  }();

  const std::string ca_dir = [&]() {
    const std::string env_path = GetEnvPathIfExists("SSL_CERT_DIR");
    if (!env_path.empty()) {
      return env_path;
    }

    return FindFirstExistingPath({
        "/etc/ssl/certs",
        "/etc/pki/tls/certs",
        "/etc/openssl/certs",
    });
  }();

  if (ca_file.empty() && ca_dir.empty()) {
    LOG_WARN("No Linux CA bundle found for version.json request; relying on OpenSSL defaults");
    return;
  }

  cli->set_ca_cert_path(ca_file, ca_dir);
  LOG_DEBUG("Configured version.json TLS CA bundle: file={}, dir={}",
            ca_file.empty() ? "<none>" : ca_file,
            ca_dir.empty() ? "<none>" : ca_dir);
}
#endif

}  // namespace

std::optional<VersionInfo> CheckUpdate() {
  // 清单源按配置顺序尝试，第一个成功即用；全部失败才返回空。
  nlohmann::json manifest;
  bool fetched = false;
  for (const auto& manifest_url : crossdesk::updater::ManifestUrls()) {
    const auto parsed = crossdesk::updater::ParseUrl(manifest_url);
    httplib::Client cli(parsed.origin);

    cli.set_connection_timeout(5);
    cli.set_read_timeout(5);
    cli.set_write_timeout(5);
    cli.set_max_timeout(15000);
    cli.set_follow_location(true);

#if defined(CPPHTTPLIB_OPENSSL_SUPPORT) && defined(__linux__)
    ConfigureLinuxCaCerts(&cli);
#endif

    auto res = cli.Get(parsed.path.c_str());
    if (!res) {
      LogHttpError(res);
      continue;
    }
    if (res->status != 200) {
      LOG_WARN("Failed to fetch version.json: HTTP status={}", res->status);
      continue;
    }
    try {
      manifest = nlohmann::json::parse(res->body);
      fetched = true;
      break;
    } catch (const std::exception& e) {
      LOG_WARN("Failed to parse version.json: {}", e.what());
    }
  }
  if (!fetched) return std::nullopt;

  try {
    auto info = ParseVersionInfo(manifest);
    if (!info) {
      LOG_WARN("version.json does not contain a valid version");
      return info;
    }
#if defined(__OHOS__)
    // A Linux package cannot be installed by Harmony's package manager.
    // Until the manifest has a Harmony artifact, use the release website.
    info->download_url = "https://crossdesk.cn";
#elif defined(__linux__)
    std::string architecture;
#if defined(__x86_64__)
    architecture = "amd64";
#elif defined(__aarch64__)
    architecture = "arm64";
#endif
    std::error_code error;
    const auto executable = std::filesystem::read_symlink("/proc/self/exe", error);
    info->download_url = LinuxUpdateDownloadUrl(
        manifest, *info, architecture,
        error ? std::filesystem::path{} : executable.parent_path());
#endif
#ifndef __OHOS__
    const auto platform = updater::PlatformKey(updater::ExecutablePath(),
#if CROSSDESK_PORTABLE
                                               true
#else
                                               false
#endif
    );
#if !defined(__linux__)
    info->download_url = updater::DownloadUrl(manifest.dump(), platform, info->version);
#endif
#if !CROSSDESK_PORTABLE
    if (updater::DownloadUrl(manifest.dump(), platform, info->version) != "https://crossdesk.cn")
      info->update_envelope = updater::SignedDownload(manifest.dump(), platform);
#endif
#endif
    LOG_INFO("Fetched version.json: latest_version={}, releaseDate={}, patch={}",
             info->version, info->release_date, info->patch);
    return info;
  } catch (const std::exception& e) {
    LOG_WARN("Failed to parse version.json: {}", e.what());
    return std::nullopt;
  }
}

}  // namespace crossdesk
