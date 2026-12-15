# Eclipse MAT: тяжёлые объекты и доминаторы

Дамп: `diagnostics/step3/heapdump.hprof` (G1, heap 256 МБ). Отчёт: `heapdump_Top_Components.zip`, страница `pages/Top_Consumers9.html`.

Retained heap — сколько памяти освободится, если удалить объект вместе со всеми зависимостями. Shallow heap — размер самого объекта без ссылок. Доля — процент от всего retained heap дампа; суммарный retained heap — около **75,5 МиБ**.

## Biggest Objects (Overview)

| Объект | Shallow, Б | Retained, МиБ |
|---|---:|---:|
| org.springframework.boot.loader.launch.LaunchedClassLoader @ 0xf00568d8 | 120 | 4.2 |
| com.example.Parser.service.ParseJobService @ 0xf1b6ab48 | 64 | 3.7 |
| org.h2.mvstore.tx.TransactionStore$TxMapBuilder$TMVMap @ 0xf19463a0 | 88 | 2.9 |
| org.springframework.beans.factory.support.DefaultListableBeanFactory @ 0xf0338e88 | 288 | 2.8 |
| org.h2.engine.SessionLocal @ 0xf147d328 | 272 | 1.3 |
| org.h2.engine.SessionLocal @ 0xf147dba8 | 272 | 1.3 |
| org.h2.engine.SessionLocal @ 0xf147d768 | 272 | 1.3 |
| org.h2.engine.SessionLocal @ 0xf147dfe8 | 272 | 1.3 |
| org.h2.engine.SessionLocal @ 0xf1478378 | 272 | 1.3 |
| org.h2.engine.SessionLocal @ 0xf147bce8 | 272 | 1.3 |
| org.h2.engine.SessionLocal @ 0xf147c228 | 272 | 1.3 |
| org.h2.engine.SessionLocal @ 0xf147c668 | 272 | 1.3 |
| org.h2.engine.SessionLocal @ 0xf147caa8 | 272 | 1.3 |
| org.h2.engine.SessionLocal @ 0xf147cee8 | 272 | 1.3 |
| org.apache.tomcat.util.threads.TaskThread @ 0xf18c6110 http-nio-8080-exec-2 Thread | 112 | 1.3 |
| org.h2.mvstore.tx.TransactionStore$TxMapBuilder$TMVMap @ 0xf1945b98 | 88 | 1.1 |

## Biggest Top-Level Dominator Classes (Overview)

| Класс | Объектов | Retained, МиБ | Доля |
|---|---:|---:|---:|
| com.example.Parser.model.Vacancy | 25097 | 18.5 | 28,77 % |
| org.h2.engine.SessionLocal | 10 | 12.8 | 19,93 % |
| java.lang.String | 56675 | 5.6 | 8,67 % |
| org.springframework.boot.loader.launch.LaunchedClassLoader | 1 | 4.2 | 6,51 % |
| org.h2.mvstore.tx.TransactionStore$TxMapBuilder$TMVMap | 7 | 3.9 | 6,12 % |
| com.example.Parser.service.ParseJobService | 1 | 3.7 | 5,74 % |
| org.springframework.beans.factory.support.DefaultListableBeanFactory | 1 | 2.8 | 4,28 % |
| java.lang.Class | 7349 | 2.2 | 3,39 % |
| org.apache.tomcat.util.threads.TaskThread | 24 | 1.3 | 2,02 % |
| java.time.Instant | 50194 | 1.1 | 1,78 % |
| org.h2.value.ValueVarchar | 26214 | 0.7 | 1,02 % |

## Leak Suspects

MAT строит эти подозрения эвристически: важен не вердикт «утечка», а то, какие объекты удерживают больше всего live heap.

### Подозрение 1

25 097 instances of com.example.Parser.model.Vacancy , loaded by org.springframework.boot.loader.launch.LaunchedClassLoader @ 0xf00568d8 occupy 19 429 392 (24,55 %) bytes. The top consumers of their minimum retained heap are byte[] (150 220 instances totaling 14 017 128), java.lang.String (150 220 instances totaling 3 605 280), and com.example.Parser.model.Vacancy (25 097 instances totaling 1 204 656). Most of these instances are referenced from one instance of java.lang.Object[] , loaded by <system class loader> , which occupies 1 305 016 (1,65 %) bytes. The instance is referenced by org.apache.tomcat.util.threads.TaskThread @ 0xf18c6110 http-nio-8080-exec-2 , loaded by org.springframework.boot.loader.launch.LaunchedClassLoader @ 0xf00568d8 . The thread org.apache.tomcat.util.threads.TaskThread @ 0xf18c6110 http-nio-8080-exec-2 keeps local variables with total size 1 333 392 (1,69 %) bytes. The top consumers of its minimum retained heap are com.example.Parser.dto.ParseJobView (25 097 instances totaling 1 204 656), java.lang.Object[] (7 instances totaling 100 720), and byte[] (2 instances totaling 16 032).

### Подозрение 2

10 instances of org.h2.engine.SessionLocal , loaded by org.springframework.boot.loader.launch.LaunchedClassLoader @ 0xf00568d8 occupy 13 459 960 (17,01 %) bytes. The top consumers of their minimum retained heap are org.h2.value.Value[] (256 488 instances totaling 12 311 104), java.lang.Object[] (109 instances totaling 1 099 480), and org.h2.command.Token$KeywordToken (336 instances totaling 8 064). Biggest instances:
