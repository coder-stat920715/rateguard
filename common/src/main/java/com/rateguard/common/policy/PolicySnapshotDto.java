package com.rateguard.common.policy;

import java.util.List;

/** All enabled policies at one monotonically increasing version. */
public record PolicySnapshotDto(long version, List<PolicyDto> policies) {
}
