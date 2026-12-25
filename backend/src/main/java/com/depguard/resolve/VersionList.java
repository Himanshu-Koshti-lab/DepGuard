package com.depguard.resolve;

import java.util.List;

/**
 * @param versions  every published version, newest first
 * @param suggested the newest finished release, leaving out previews such as RC and SNAPSHOT
 */
public record VersionList(List<String> versions, String suggested) {}
