package com.kitex.mom.qms.task;

import com.kitex.mom.qms.service.impl.QmsFirstPassReportService;

import lombok.RequiredArgsConstructor;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** QMS 内置的期间报表扫描器，独立于网页会话和其他质量后台任务。 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@RequiredArgsConstructor
public class QmsFirstPassReportJob {

	private final QmsFirstPassReportService reports;

	/**
	 * 各实例使用一个报表扫描线程，跨实例的认领上限由数据库短事务控制。
	 * 以调度接口暴露 Bean，使 Spring Boot 仍为普通异步任务配置默认执行器。
	 */
	@Bean("qmsFirstPassReportScheduler")
	TaskScheduler reportScheduler() {
		var scheduler = new ThreadPoolTaskScheduler();
		scheduler.setPoolSize(1);
		scheduler.setThreadNamePrefix("qms-fpy-report-");
		return scheduler;
	}

	/** 未安装本节数据库对象的环境由服务就绪探针直接跳过。 */
	@Scheduled(fixedDelay = 5000, scheduler = "qmsFirstPassReportScheduler")
	void scan() {
		reports.dispatchNext();
	}
}
