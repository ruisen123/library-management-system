# 第三方组件与素材许可说明（THIRD_PARTY_NOTICES）

本仓库**由作者编写的代码、脚本、SQL、文档与测试**采用 MIT 许可（见根目录 [LICENSE](LICENSE)）。
仓库中打包或依赖的**第三方组件与素材**分别适用其各自的许可；本文件汇总这些组件、许可类型与许可全文位置。
对外分发本仓库/构建产物/容器镜像/交付包时，请随附本文件与 `third-party-licenses/` 下的许可全文。

> 本仓库**不包含**任何出版社图书封面、平台图标或其他来源不明的素材：`frontend/public/covers/*.jpg` 是用 CC0/公有领域底图自制的示例封面（来源见 `frontend/public/covers/ATTRIBUTION.md`），`frontend/public/favicon.svg` 为项目原创图标。

---

## 1. 前端运行时依赖（bundled 到 `frontend/dist`）

| 组件 | 版本 | 许可 |
|---|---|---|
| vue | 3.5.44 | MIT |
| vue-router | 4.6.4 | MIT |
| pinia | 2.3.1 | MIT |
| axios | 1.20.0 | MIT |
| element-plus | 2.14.7 | MIT |
| @element-plus/icons-vue | 2.3.2 | MIT |
| **echarts** | 6.1.0 | **Apache-2.0**（含 NOTICE） |

- ECharts 的许可与 NOTICE 已随前端构建产物分发：`frontend/public/licenses/echarts-LICENSE.txt`、`frontend/public/licenses/echarts-NOTICE.txt`（构建后位于 `dist/licenses/`）。
- 开发/测试依赖（不进入生产产物）：vite、vitest、eslint、prettier、jsdom、unplugin-vue-components、@vitejs/plugin-vue、eslint-plugin-vue、vue-eslint-parser、globals、@eslint/js、@vue/eslint-config-prettier（均为 MIT）；`test/browser` 的 playwright（Apache-2.0）。

## 2. 后端运行时依赖（打包进 `libms-backend-*.jar` 的 `BOOT-INF/lib/`，共 89 个 jar）

### 2.1 需要特别注意的许可

| 组件 | 版本 | 许可 | 说明 |
|---|---|---|---|
| **mysql-connector-j** | 8.3.0 | **GPLv2 + Universal FOSS Exception 1.0** | 许可全文（含 FOSS Exception）：`third-party-licenses/MySQL-Connector-J-8.3.0-LICENSE.txt`。FOSS Exception 允许与 OSI 许可代码组合、按各自许可分发，**不要求**本项目改为 GPL |
| **hutool-all** | 5.8.27 | **MulanPSL-2.0（木兰宽松许可证 v2）** | `third-party-licenses/MulanPSL-2.0.txt`；宽松许可，需保留声明 |
| **jsqlparser** | 4.6 | **LGPL-2.1 或 Apache-2.0（双许可）** | 本项目**选择 Apache-2.0**（`third-party-licenses/Apache-2.0.txt`）；LGPL 文本亦附于 `third-party-licenses/LGPL-2.1-only.txt` 供对照 |
| **logback-classic / logback-core** | 1.5.34 | **EPL-2.0 或 LGPL-2.1（双许可）** | 本项目**选择 EPL-2.0**（`third-party-licenses/EPL-2.0.txt`） |
| jakarta.annotation-api | 2.1.1 | EPL-2.0 | `third-party-licenses/EPL-2.0.txt` |
| jakarta.mail | 2.0.5 | EPL-2.0 | 同上 |
| angus-activation / jakarta.activation-api / jakarta.xml.bind-api / jaxb-core / jaxb-runtime / txw2 / istack-commons-runtime | 2.0.3 / 2.1.4 / 4.0.5 / 4.0.9 / 4.0.9 / 4.0.9 / 4.1.2 | EDL-1.0 / BSD-3-Clause | `third-party-licenses/EDL-1.0.txt`、`third-party-licenses/BSD-3-Clause.txt`、`third-party-licenses/jaxb-4.0.9-NOTICE.md` |
| curvesapi | 1.08 | BSD-3-Clause | `third-party-licenses/BSD-3-Clause.txt` |
| slf4j-api / jul-to-slf4j / webjars-locator-lite | 2.0.18 / 2.0.18 / 1.1.3 | MIT | `third-party-licenses/MIT.txt` |

### 2.2 Apache-2.0 组件（`third-party-licenses/Apache-2.0.txt`）

HikariCP 6.3.3、SparseBitSet 1.3、cache-api 1.1.1、classmate 1.7.3、commons-codec 1.18.0、commons-collections4 4.4、commons-compress 1.27.1、commons-csv 1.11.0、commons-io 2.18.0、commons-lang3 3.18.0、commons-math3 3.6.1、easyexcel / easyexcel-core / easyexcel-support 4.0.3 / 4.0.3 / 3.3.4、ehcache 3.10.9、hibernate-validator 8.0.3.Final、jackson-annotations / jackson-core / jackson-databind / jackson-dataformat-yaml / jackson-datatype-jdk8 / jackson-datatype-jsr310 / jackson-module-parameter-names 2.21 / 2.21.10 / 2.21.10 / 2.21.10 / 2.21.10 / 2.21.10 / 2.21.10、jakarta.validation-api 3.0.2、jboss-logging 3.6.3.Final、jjwt-api / jjwt-impl / jjwt-jackson 0.12.5、jspecify 1.0.0、knife4j-openapi3-jakarta-spring-boot-starter / knife4j-openapi3-ui 5.0.0、log4j-api / log4j-to-slf4j 2.25.6、micrometer-commons / micrometer-observation 1.15.12、mybatis 3.5.15、mybatis-plus / mybatis-plus-annotation / mybatis-plus-core / mybatis-plus-extension / mybatis-plus-spring-boot-autoconfigure / mybatis-plus-spring-boot3-starter 3.5.5、mybatis-spring 3.0.3、poi / poi-ooxml / poi-ooxml-lite 5.4.0、snakeyaml 2.4、spring-aop / spring-beans / spring-context / spring-context-support / spring-core / spring-expression / spring-jcl / spring-jdbc / spring-tx / spring-web / spring-webmvc 6.2.19、spring-boot / spring-boot-autoconfigure / spring-boot-jarmode-tools 3.5.16、springdoc-openapi-starter-common / springdoc-openapi-starter-webmvc-api / springdoc-openapi-starter-webmvc-ui 2.10.2、swagger-annotations-jakarta / swagger-core-jakarta / swagger-models-jakarta 2.2.56、tomcat-embed-core / tomcat-embed-el / tomcat-embed-websocket 10.1.63、xmlbeans 5.3.0。

> 说明：上表所列 jar 中，部分 jar 内部未自带 `META-INF/LICENSE`/`NOTICE`（见审计记录）；本仓库通过本文件与 `third-party-licenses/` 统一补齐随附义务。Apache-2.0 要求的分发义务为：附许可证副本、保留版权与 NOTICE（上游有 NOTICE 时）、对修改处作说明。

### 2.3 仅测试/构建期使用（不进入生产 jar）

- `spring-boot-starter-test`（JUnit 5、AssertJ、Mockito 等，均 Apache-2.0 / EPL-2.0 / MIT）
- `lombok`（MIT，optional，打包时已排除）
- Maven 构建镜像与 npm 构建工具链（见第 4 节）

## 3. 示例素材与自有资产

| 资产 | 说明 | 许可/来源 |
|---|---|---|
| `frontend/public/covers/*.jpg`（6 张） | 示例数据用封面：CC0 / 公有领域底图 + 书名文字合成 | 底图来源与许可逐张记录于 `frontend/public/covers/ATTRIBUTION.md`（CC0 1.0 / Public domain） |
| `frontend/public/favicon.svg` | 项目原创图标（手写 SVG） | MIT |
| `frontend/public/licenses/echarts-*.txt` | ECharts 的 Apache-2.0 许可与 NOTICE 副本 | Apache-2.0 |

## 4. 部署/构建基础镜像（不在本仓库内，由 Docker 拉取）

| 镜像 | 用途 | 许可要点 |
|---|---|---|
| `mysql:8.0` | 数据库 | MySQL Server 为 GPLv2；镜像内各组件的许可文本随镜像分发 |
| `eclipse-temurin:21-jre-jammy` | 后端运行时 | GPLv2 + Classpath Exception（镜像内 `/opt/java/openjdk/legal/` 与 `/usr/share/doc/*/copyright` 含全文） |
| `nginx:1.27-alpine` | 前端托管/反代 | nginx 为 BSD-2-Clause（镜像内 `/usr/share/licenses/nginx/COPYRIGHT`） |
| `maven:3.9-eclipse-temurin-21`、`node:22-alpine` | 仅构建期 | 同上各类许可 |

**如果你对外分发包含上述镜像/镜像 tar 的交付包**（例如 `docker save` 产物），GPLv2 的"随附许可文本 + 提供对应源码或书面要约"义务由分发者承担；本项目不随仓库分发这些镜像。若只是分发本仓库源码与 `THIRD_PARTY_NOTICES.md` + `third-party-licenses/`，则上述镜像由使用者自行 `docker pull` / `docker compose build` 获取。

## 5. 许可全文位置

- 本仓库自有许可：`LICENSE`（MIT）
- 第三方许可全文：`third-party-licenses/`（Apache-2.0、MIT、BSD-3-Clause、EDL-1.0、EPL-2.0、GPL-2.0-only、LGPL-2.1-only、MulanPSL-2.0、MySQL-Connector-J-8.3.0-LICENSE、jaxb-4.0.9-NOTICE）
- 随前端产物分发的许可：`frontend/public/licenses/`（构建后 `dist/licenses/`）

## 6. 商标声明

本项目的名称「LibMS」与图标为项目自有标识。文中提及的 Spring Boot、MyBatis-Plus、MySQL、Oracle、Vue、Element Plus、Apache ECharts、Eclipse Temurin、Nginx 等名称与商标归各自权利人所有，本项目与上述权利人无关联，亦未获得其背书。
