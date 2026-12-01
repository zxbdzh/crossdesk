#include "linux_update_download.h"

#include <fstream>
#include <nlohmann/json.hpp>

#include "updater/update_origins.h"

namespace crossdesk {

std::string LinuxUpdateDownloadUrl(const nlohmann::json& manifest,
                                   const VersionInfo& latest,
                                   const std::string& architecture,
                                   const std::filesystem::path& executable_dir) {
  const std::string fallback = "https://github.com/kunkundi/crossdesk/releases";
  if ((architecture != "amd64" && architecture != "arm64") ||
      executable_dir.empty()) {
    return fallback;
  }

  std::string package_name = "crossdesk";
  const auto marker = executable_dir / "package-name";
  std::error_code error;
  const bool has_marker = std::filesystem::exists(marker, error);
  if (error) return fallback;
  if (has_marker) {
    std::ifstream file(marker);
    if (!std::getline(file, package_name)) return fallback;
  }
  std::string key = "linux-" + architecture;
  if (package_name == "crossdesk-virtual-desktop-xfce") {
    key += "-virtual-desktop-xfce";
  } else if (package_name != "crossdesk") {
    return fallback;
  }

  try {
    const auto& download = manifest.at("downloads").at(key);
    const auto version = ParseVersionInfoJSON(download.dump());
    // A partial release can leave older downloads in the merged manifest.
    if (!version || version->version != latest.version ||
        IsNewerVersionWithMetadata(version->version, latest.version,
                                   latest.release_date, latest.patch)) {
      return fallback;
    }
    const std::string filename = package_name + "-linux-" + architecture +
                                 "-v" + latest.version + ".deb";
    // 清单里的 url 可能指向任一镜像；只要文件名匹配就认可，返回首个镜像地址。
    if (download.at("filename") != filename) return fallback;
    for (const auto& origin : updater::SplitList(updater::kDownloadOrigins)) {
      if (download.at("url") == updater::JoinUrl(origin, filename)) {
        return updater::JoinUrl(updater::FirstDownloadOrigin(), filename);
      }
    }
  } catch (const nlohmann::json::exception&) {
  }
  return fallback;
}

}  // namespace crossdesk
