# Hmall 电商平台 - Spring Cloud微服务架构

基于Spring Cloud Alibaba的微服务电商项目，采用前后端分离架构，支持商品管理、购物车、订单、支付等核心业务功能。

## 📋 项目简介

Hmall是一个完整的B2C电商平台，采用微服务架构设计，实现了用户服务、商品服务、购物车服务、订单服务、支付服务等核心模块。项目使用Spring Cloud Alibaba技术栈，集成了Nacos服务发现与配置中心、Gateway网关、OpenFeign服务调用等主流微服务组件。

## 🛠️ 技术栈

### 后端技术
- **基础框架**: Java 11 + Spring Boot 2.7.x
- **微服务**: Spring Cloud + Spring Cloud Alibaba
- **服务注册与配置**: Nacos
- **API网关**: Spring Cloud Gateway
- **服务调用**: OpenFeign
- **持久层**: MyBatis-Plus
- **数据库**: MySQL 8.0
- **搜索引擎**: Elasticsearch 7.x
- **消息队列**: RabbitMQ
- **缓存**: Redis
- **容器化**: Docker + Docker Compose

### 前端技术
- Vue.js
- Element UI
- Axios

## 📁 项目结构
hmall/ 
├── hm-common/ # 公共模块（工具类、通用配置、异常处理） 
├── hm-api/ # API接口模块（Feign Client、DTO定义） 
├── hm-gateway/ # API网关服务 
├── item-service/ # 商品服务（8081） 
├── cart-service/ # 购物车服务（8082） 
├── order-service/ # 订单服务（8083） 
├── pay-service/ # 支付服务（8084） 
├── user-service/ # 用户服务（8085） 
└── hm-service/ # 单体服务版本（用于对比学习）

## 🚀 快速开始

### 前置要求

- JDK 11+
- Maven 3.6+
- MySQL 8.0+
- Redis 6.0+
- RabbitMQ 3.8+
- Elasticsearch 7.x
- Docker & Docker Compose（可选，推荐）

### 环境准备

#### 方式一：Docker Compose部署（推荐）
bash
启动所有中间件服务（MySQL、Redis、RabbitMQ、Elasticsearch、Nacos）
docker-compose up -d
查看服务状态
docker-compose ps
#### 方式二：手动安装中间件

1. 安装并启动MySQL，创建数据库 `hmall`
2. 导入初始化SQL脚本（位于各服务的resources目录）
3. 安装并启动Redis、RabbitMQ、Elasticsearch
4. 安装并启动Nacos Server

### 编译项目

bash
克隆项目
git clone https://github.com/charonn0615/mall.git cd mall
编译打包
mvn clean package -DskipTests

## 🔐 安全说明

- 使用JWT进行用户认证
- 密码采用BCrypt加密存储
- 敏感配置信息不提交到Git仓库
- API接口权限控制

## 📝 API文档

项目使用Swagger生成API文档，启动服务后访问：http://localhost:8080/doc.html

## 🤝 贡献指南

欢迎提交Issue和Pull Request！

1. Fork本仓库
2. 创建特性分支 (`git checkout -b feature/AmazingFeature`)
3. 提交更改 (`git commit -m 'Add some AmazingFeature'`)
4. 推送到分支 (`git push origin feature/AmazingFeature`)
5. 开启Pull Request

## 📄 许可证

本项目采用 MIT 许可证 - 查看 [LICENSE](LICENSE) 文件了解详情

## 👨‍💻 作者

**charonn0615**

- GitHub: [@charonn0615](https://github.com/charonn0615)

## 🙏 致谢

- [Spring Boot](https://spring.io/projects/spring-boot)
- [Spring Cloud Alibaba](https://spring.io/projects/spring-cloud-alibaba)
- [MyBatis-Plus](https://baomidou.com/)
- [Vue.js](https://vuejs.org/)

---

⭐ 如果这个项目对你有帮助，请给个Star支持一下！
