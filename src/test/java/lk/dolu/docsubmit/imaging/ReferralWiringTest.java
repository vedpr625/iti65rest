package lk.dolu.docsubmit.imaging;

import lk.dolu.docsubmit.controller.ReferralController;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** The referral beans must start in a real Spring context (two constructors once broke startup) and stay off by default. */
class ReferralWiringTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(ReferralService.class, ReferralController.class)
            .withBean(ReferralJobRepository.class, () -> mock(ReferralJobRepository.class));

    @Test void startsWhenImagingIsEnabled() {
        runner.withPropertyValues("imaging.orthanc.enabled=true").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).hasSingleBean(ReferralService.class).hasSingleBean(ReferralController.class);
        });
    }

    @Test void absentWhenImagingIsOff() {
        runner.run(ctx -> assertThat(ctx).doesNotHaveBean(ReferralService.class).doesNotHaveBean(ReferralController.class));
    }
}
