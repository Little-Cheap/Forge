package com.forge.channel.channel;

import com.forge.common.error.ForgeException;
import com.forge.spi.channel.ChannelAdapter;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 渠道适配器注册表。M0 没有具体适配器，M6 接入飞书/企业微信时只需注册 ChannelAdapter Bean。
 */
@Component
public class ChannelAdapterRegistry {

    private final List<ChannelAdapter> adapters;

    public ChannelAdapterRegistry(List<ChannelAdapter> adapters) {
        this.adapters = adapters;
    }

    public List<String> supportedTypes() {
        return adapters.stream().map(ChannelAdapter::channelType).toList();
    }

    public ChannelAdapter require(String channelType) {
        return adapters.stream()
                .filter(adapter -> adapter.channelType().equals(channelType))
                .findFirst()
                .orElseThrow(() -> ForgeException.notImplemented(
                        "渠道 " + channelType + " 未接入，渠道适配将在 M6 里程碑提供"));
    }
}
