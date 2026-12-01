#ifndef _UPDATE_ORIGINS_H_
#define _UPDATE_ORIGINS_H_

#include <string>
#include <vector>

// 更新源可用编译期宏覆盖，fork 版本据此指向自己的清单与下载镜像。
// 默认值保持上游官方源，未定义宏的构建行为不变。
// 两个宏都是逗号分隔的有序列表：清单按顺序尝试，下载镜像按顺序回退。
// 条目可以是完整 URL 或 URL 前缀，允许带路径，便于走 GitHub Releases 与国内加速镜像。
#ifndef CROSSDESK_UPDATE_MANIFEST_URLS
#define CROSSDESK_UPDATE_MANIFEST_URLS "https://version.crossdesk.cn/version.json"
#endif
#ifndef CROSSDESK_UPDATE_DOWNLOAD_ORIGINS
#define CROSSDESK_UPDATE_DOWNLOAD_ORIGINS "https://downloads.crossdesk.cn"
#endif
// GitHub Releases 之类的地址会 302 跳到 CDN；上游默认关闭跳转，
// 使用镜像源（清单里的 url 已由签名与哈希校验）时才需要打开。
#ifndef CROSSDESK_UPDATE_FOLLOW_REDIRECTS
#define CROSSDESK_UPDATE_FOLLOW_REDIRECTS 0
#endif

namespace crossdesk::updater {

inline constexpr const char* kManifestUrls = CROSSDESK_UPDATE_MANIFEST_URLS;
inline constexpr const char* kDownloadOrigins = CROSSDESK_UPDATE_DOWNLOAD_ORIGINS;

// 逗号分隔列表拆成有序数组；空格被忽略，空项丢弃。
inline std::vector<std::string> SplitList(const char* list) {
  std::vector<std::string> values;
  std::string current;
  for (const char* p = list; *p; ++p) {
    if (*p == ',') {
      if (!current.empty()) values.push_back(current);
      current.clear();
    } else if (*p != ' ') {
      current += *p;
    }
  }
  if (!current.empty()) values.push_back(current);
  return values;
}

// 拼接镜像前缀与文件名；前缀末尾有无斜杠都接受。
inline std::string JoinUrl(const std::string& base, const std::string& filename) {
  if (base.empty()) return filename;
  return base.back() == '/' ? base + filename : base + "/" + filename;
}

// httplib 的 Client 只接受 scheme://host[:port]，路径要单独传给 Get。
struct ParsedUrl {
  std::string origin;
  std::string path;
};

inline ParsedUrl ParseUrl(const std::string& url) {
  const auto scheme = url.find("://");
  const auto path_start = url.find('/', scheme == std::string::npos ? 0 : scheme + 3);
  if (path_start == std::string::npos) return {url, "/"};
  return {url.substr(0, path_start), url.substr(path_start)};
}

inline std::string FirstDownloadOrigin() {
  const auto origins = SplitList(kDownloadOrigins);
  // 空列表时退回官方源，避免生成非法 URL。
  return origins.empty() ? std::string("https://downloads.crossdesk.cn") : origins.front();
}

inline std::vector<std::string> ManifestUrls() {
  auto urls = SplitList(kManifestUrls);
  // 空列表时退回官方清单，避免完全没有更新检查。
  if (urls.empty()) urls.push_back("https://version.crossdesk.cn/version.json");
  return urls;
}

}  // namespace crossdesk::updater

#endif
