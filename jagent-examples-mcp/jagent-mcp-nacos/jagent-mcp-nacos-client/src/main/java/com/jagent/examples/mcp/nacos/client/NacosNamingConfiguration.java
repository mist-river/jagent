package com.jagent.examples.mcp.nacos.client;

import com.alibaba.nacos.api.PropertyKeyConst;
import com.alibaba.nacos.api.exception.NacosException;
import com.alibaba.nacos.client.naming.NacosNamingService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Properties;

/**
 * Builds the {@link NacosNamingService} directly from the raw nacos-client SDK.
 *
 * <p>No Spring Cloud dependency on the client side: discovery only needs the
 * naming service (query instances by service name, subscribe to changes), so
 * this keeps the client free of the Spring Cloud / Spring Boot version matrix
 * entirely.
 */
@Configuration
public class NacosNamingConfiguration {

    @Bean(destroyMethod = "shutDown")
    public NacosNamingService nacosNamingService(
            @Value("${jagent.nacos.server-addr}") final String serverAddr) throws NacosException {
        final Properties properties = new Properties();
        properties.setProperty(PropertyKeyConst.SERVER_ADDR, serverAddr);
        properties.setProperty(PropertyKeyConst.NAMESPACE, "");
        return new NacosNamingService(properties);
    }
}
