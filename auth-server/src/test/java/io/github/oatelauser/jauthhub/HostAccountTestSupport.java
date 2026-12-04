package io.github.oatelauser.jauthhub;

import java.util.Objects;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;

final class HostAccountTestSupport {

    private HostAccountTestSupport() {}

    static HostAccountAuthority localAuthority(JdbcTemplate jdbc) {
        var sources = new StaticListableBeanFactory();
        return new HostAccountAuthority(
                jdbc,
                new JdbcTransactionManager(Objects.requireNonNull(jdbc.getDataSource())),
                new AccountAccessRevocation(jdbc),
                sources.getBeanProvider(HostAccountStateSource.class));
    }
}
