package com.campus.delivery.config;

import com.campus.delivery.common.crypto.DecryptParamResolver;
import com.campus.delivery.security.AuthInterceptor;
import com.campus.delivery.security.RateLimitInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;

import java.util.List;

/**
 * Web 层配置：拦截器、跨域、静态资源（上传文件与接口文档）。
 */
@Configuration
@RequiredArgsConstructor
public class WebMvcConfig implements WebMvcConfigurer {

    private final AuthInterceptor authInterceptor;
    private final RateLimitInterceptor rateLimitInterceptor;

    @Value("${campus.cors.allowed-origins}")
    private List<String> allowedOrigins;

    @Value("${campus.file.local-path:./uploads}")
    private String localFilePath;

    /** 公开接口白名单：无需登录即可访问 */
    private static final String[] PUBLIC_PATHS = {
            "/auth/login",
            "/auth/register",
            // 注册页角色下拉：角色来自 sys_role，公开只读
            "/auth/roles",
            "/shops/**",
            "/dishes/**",
            "/rank/**",
            // 注意：不要在这里加 "/reviews"。excludePathPatterns 只能按路径排除，
            // 加了会把 POST /reviews（学生提交评价）也放行，导致控制器拿不到登录态而抛 401。
            // 「评价列表公开、提交需登录」由 AuthInterceptor#PUBLIC_GET_PATHS 按方法处理。
            "/error",
            "/static/**",
            // 文件下载保持可直链访问（<a href> 不带 token）；上传/删除/列表必须登录并走权限校验
            "/files/*/download",
            // 字典数据（分类/配置）公开只读，PPT 第 21 页演示用
            "/dicts/**",
            "/ws/**",
            // 接口文档
            "/doc.html",
            "/webjars/**",
            "/swagger-ui/**",
            "/swagger-ui.html",
            "/v3/api-docs/**"
    };

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // 顺序很重要：先鉴权（写入 UserContext），再限流（按用户ID计数时要用到）
        registry.addInterceptor(authInterceptor)
                .addPathPatterns("/**")
                .excludePathPatterns(PUBLIC_PATHS)
                .order(1);
        // 限流对全路径生效（包括登录这类公开接口），具体是否限流由 @RateLimit 决定
        registry.addInterceptor(rateLimitInterceptor)
                .addPathPatterns("/**")
                .order(2);
    }

    /** 自定义参数解析器：@DecryptParam 标注的参数先解密再校验 */
    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(new DecryptParamResolver());
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**")
                .allowedOriginPatterns(allowedOrigins.toArray(new String[0]))
                .allowedMethods("GET", "POST", "PUT", "DELETE", "PATCH", "OPTIONS")
                .allowedHeaders("*")
                .allowCredentials(true)
                .maxAge(3600);
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        // 菜品图片：优先本地上传目录，找不到时回退到源码资源（随 Git/JAR 分发）
        // no-cache 让浏览器每次校验 Last-Modified，换图后不会长期显示旧缓存
        registry.addResourceHandler("/static/dishes/**")
                .addResourceLocations("file:" + ensureTrailingSlash(localFilePath) + "dishes/",
                        "classpath:/dish-images/")
                .setCacheControl(CacheControl.noCache());

        // 本地存储的上传文件（生产环境改用对象存储后本段可移除）
        registry.addResourceHandler("/static/**")
                .addResourceLocations("file:" + ensureTrailingSlash(localFilePath));

        // Knife4j / springdoc 静态资源
        registry.addResourceHandler("/doc.html")
                .addResourceLocations("classpath:/META-INF/resources/");
        registry.addResourceHandler("/webjars/**")
                .addResourceLocations("classpath:/META-INF/resources/webjars/");
    }

    private String ensureTrailingSlash(String path) {
        return path.endsWith("/") ? path : path + "/";
    }
}
