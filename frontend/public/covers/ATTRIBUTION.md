# 示例封面来源与许可（示例数据用，非真实出版社封面）

本目录 6 张 `<isbn>.jpg` 是**本项目自制的示例封面**：取下列 **CC0 / 公有领域**图片为底图，经裁剪、压暗、叠加书名与作者文字合成，供演示种子数据展示使用。
它们**不是**对应图书的真实出版社封面；底图与成品均不构成对任何出版社封面设计的复制。

| 文件（书名） | 底图来源（Wikimedia Commons） | 作者 | 底图许可 |
|---|---|---|---|
| `9787111544937.jpg`（深入理解计算机系统） | StockSnap「Computer Chip」（ID `IOZ1RNUBRY`，`https://cdn.stocksnap.io/img-thumbs/960w/IOZ1RNUBRY.jpg`，经 Openverse 索引标注 CC0 1.0） | Lenharth Systems | CC0 1.0 |
| `9787111407010.jpg`（算法导论） | [File:Hedge maze in Parque São Roque da Lameira 5.jpg](https://commons.wikimedia.org/wiki/File:Hedge_maze_in_Parque_S%C3%A3o_Roque_da_Lameira_5.jpg) | Joseolgon | CC0 1.0 |
| `9787111641247.jpg`（深入理解Java虚拟机） | [File:Roasted coffee beans.jpg](https://commons.wikimedia.org/wiki/File:Roasted_coffee_beans.jpg) | MarkSweep | Public domain |
| `9787020002207.jpg`（红楼梦） | [File:Hongloumeng Tuyong Cai luan.jpg](https://commons.wikimedia.org/wiki/File:Hongloumeng_Tuyong_Cai_luan.jpg)（改琦《红楼梦图咏》，清代，公有领域） | 改琦（Gai Qi） | Public domain |
| `9787101052039.jpg`（万历十五年） | [File:Landscape Painting 01.jpg](https://commons.wikimedia.org/wiki/File:Landscape_Painting_01.jpg)（首都博物馆藏山水画） | Shan Chou / Gary Todd 摄 | CC0 1.0 |
| `9787020001392.jpg`（平凡的世界） | [File:Tree and wheat field in Röe 3.jpg](https://commons.wikimedia.org/wiki/File:Tree_and_wheat_field_in_R%C3%B6e_3.jpg) | W.carter | CC0 1.0 |

说明：

- CC0 1.0（<https://creativecommons.org/publicdomain/zero/1.0/>）与 Public domain 图片无署名义务；上表为来源留痕，便于审计。
- 合成时用系统字体（微软雅黑）渲染书名文字，成品图片中不含字体文件。
- 若需替换为真实封面，请确认你已获得相应出版社/权利人的授权；不要放入来自小红书、豆瓣、电商等渠道的他人图片。
- `BookCover.vue` 在缺少封面或加载失败时仍会按书名哈希生成渐变书脊，不依赖本目录也可正常运行。
