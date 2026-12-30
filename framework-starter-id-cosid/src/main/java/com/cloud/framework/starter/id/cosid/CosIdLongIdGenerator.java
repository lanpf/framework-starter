package com.cloud.framework.starter.id.cosid;

import com.cloud.framework.id.LongIdGenerator;
import com.cloud.framework.kernel.validation.Require;
import lombok.RequiredArgsConstructor;
import me.ahoo.cosid.provider.IdGeneratorProvider;

@RequiredArgsConstructor
public class CosIdLongIdGenerator implements LongIdGenerator {
    private final IdGeneratorProvider idGeneratorProvider;

    @Override
    public Long nextId(String name) {
        Require.notBlank(name, "Generator name must not be blank.");
        return idGeneratorProvider.getRequired(name).generate();
    }
}
