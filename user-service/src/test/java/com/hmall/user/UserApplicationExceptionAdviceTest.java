package com.hmall.user;

import com.hmall.common.advice.CommonExceptionAdvice;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

class UserApplicationExceptionAdviceTest {

    @Test
    void importsCommonExceptionAdviceForControlledHttpErrors() {
        Import imported = UserApplication.class.getAnnotation(Import.class);

        assertThat(imported).isNotNull();
        assertThat(Arrays.asList(imported.value())).contains(CommonExceptionAdvice.class);
    }
}
