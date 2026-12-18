# JFR: аллокации по классам и стекам

Источник — события `jdk.ObjectAllocationSample` из JFR-записей Шага 4. Сэмплы считаются по количеству событий; вес — по полю `weight`, которое JFR оценивает через TLAB. Если редкий класс получает огромный вес, это обычно значит, что он попал на границу TLAB, а не что он действительно съел столько памяти.

## parse-burst

JFR: `jfr-parse-burst.jfr`, событий `jdk.ObjectAllocationSample`: **1282**, сумма весов сэмплов: **0.55 ГБ**. Это не объём аллокаций: JFR приписывает сэмплу вес TLAB, поэтому сумма весов и доли по весу могут быть завышены в десятки раз. Для объёма используйте GC-лог, для структуры — количество сэмплов.

### Классы: выборка и вес

| Класс | Сэмплов | Доля сэмплов | Доля веса |
|---|---:|---:|---:|
| `[B` | 311 | 24.26% | 13.88% |
| `java.util.concurrent.locks.AbstractQueuedSynchronizer$ConditionNode` | 110 | 8.58% | 0.09% |
| `java.time.Instant` | 62 | 4.84% | 14.28% |
| `io.netty.channel.DefaultChannelPromise` | 50 | 3.90% | 6.92% |
| `java.lang.String` | 47 | 3.67% | 1.26% |
| `[Ljava.lang.Object;` | 39 | 3.04% | 1.27% |
| `java.net.URI` | 24 | 1.87% | 37.62% |
| `java.util.ArrayList$Itr` | 24 | 1.87% | 0.76% |
| `java.util.ArrayList$ArrayListSpliterator` | 24 | 1.87% | 0.01% |
| `java.util.ArrayList` | 22 | 1.72% | 0.59% |

### Где аллоцируется `byte[]` (311 сэмплов)

| Стек (верхний кадр) | Сэмплов | Доля `byte[]` |
|---|---:|---:|
| `java.nio.HeapByteBuffer.<init>:71` | 104 | 33.44% |
| `java.util.Arrays.copyOfRangeByte:3863` | 31 | 9.97% |
| `java.util.Arrays.copyOf:3541` | 27 | 8.68% |
| `java.lang.StringUTF16.compress:161` | 20 | 6.43% |
| `io.netty.util.internal.PlatformDependent.allocateUninitializedArray:396` | 18 | 5.79% |
| `java.lang.String.<init>:577` | 16 | 5.14% |
| `java.lang.AbstractStringBuilder.<init>:101` | 16 | 5.14% |
| `java.lang.String.<init>:545` | 13 | 4.18% |
| `java.util.Arrays.copyOfRange:3856` | 12 | 3.86% |
| `java.lang.String.<init>:4776` | 11 | 3.54% |

## parse-load

JFR: `jfr-parse-load.jfr`, событий `jdk.ObjectAllocationSample`: **4683**, сумма весов сэмплов: **116.84 ГБ**. Это не объём аллокаций: JFR приписывает сэмплу вес TLAB, поэтому сумма весов и доли по весу могут быть завышены в десятки раз. Для объёма используйте GC-лог, для структуры — количество сэмплов.

### Классы: выборка и вес

| Класс | Сэмплов | Доля сэмплов | Доля веса |
|---|---:|---:|---:|
| `[B` | 1173 | 25.05% | 1.18% |
| `[Ljava.lang.Object;` | 365 | 7.79% | 0.26% |
| `java.lang.String` | 142 | 3.03% | 0.10% |
| `java.util.ArrayList` | 126 | 2.69% | 0.02% |
| `[Ljava.util.HashMap$Node;` | 102 | 2.18% | 0.05% |
| `java.util.concurrent.locks.AbstractQueuedSynchronizer$ConditionNode` | 92 | 1.96% | 0.00% |
| `java.util.concurrent.ConcurrentHashMap$Node` | 83 | 1.77% | 0.02% |
| `java.time.Instant` | 67 | 1.43% | 95.68% |
| `java.nio.HeapCharBuffer` | 66 | 1.41% | 0.01% |
| `java.util.HashMap` | 65 | 1.39% | 0.03% |

### Где аллоцируется `byte[]` (1173 сэмплов)

| Стек (верхний кадр) | Сэмплов | Доля `byte[]` |
|---|---:|---:|
| `java.util.Arrays.copyOf:3541` | 213 | 18.16% |
| `java.lang.String.<init>:577` | 193 | 16.45% |
| `java.lang.String.<init>:545` | 141 | 12.02% |
| `java.util.Arrays.copyOfRangeByte:3863` | 129 | 11.00% |
| `io.netty.util.internal.PlatformDependent.allocateUninitializedArray:396` | 111 | 9.46% |
| `java.lang.AbstractStringBuilder.<init>:101` | 72 | 6.14% |
| `jdk.internal.misc.Unsafe.allocateUninitializedArray:1380` | 61 | 5.20% |
| `java.lang.StringUTF16.compress:161` | 44 | 3.75% |
| `java.nio.HeapByteBuffer.<init>:71` | 33 | 2.81% |
| `java.lang.String.<init>:4776` | 29 | 2.47% |

## read-before-growth

JFR: `jfr-read-before-growth.jfr`, событий `jdk.ObjectAllocationSample`: **8882**, сумма весов сэмплов: **113.94 ГБ**. Это не объём аллокаций: JFR приписывает сэмплу вес TLAB, поэтому сумма весов и доли по весу могут быть завышены в десятки раз. Для объёма используйте GC-лог, для структуры — количество сэмплов.

### Классы: выборка и вес

| Класс | Сэмплов | Доля сэмплов | Доля веса |
|---|---:|---:|---:|
| `[Ljava.lang.Object;` | 2249 | 25.32% | 26.55% |
| `java.util.stream.Nodes$CollectorTask` | 755 | 8.50% | 1.35% |
| `org.hibernate.engine.internal.EntityEntryImpl` | 605 | 6.81% | 10.04% |
| `java.lang.Long` | 548 | 6.17% | 9.67% |
| `org.hibernate.engine.internal.StatefulPersistenceContext$EntityHolderImpl` | 546 | 6.15% | 9.78% |
| `com.example.Parser.model.Vacancy` | 511 | 5.75% | 9.60% |
| `[J` | 443 | 4.99% | 1.02% |
| `java.util.stream.Nodes$ToArrayTask$OfRef` | 411 | 4.63% | 0.38% |
| `org.hibernate.engine.internal.EntityEntryContext$ManagedEntityImpl` | 383 | 4.31% | 6.82% |
| `java.util.HashMap$Node` | 370 | 4.17% | 6.59% |

### Где аллоцируется `byte[]` (35 сэмплов)

| Стек (верхний кадр) | Сэмплов | Доля `byte[]` |
|---|---:|---:|
| `jdk.internal.misc.Unsafe.allocateUninitializedArray:1380` | 17 | 48.57% |
| `java.util.Arrays.copyOf:3541` | 8 | 22.86% |
| `java.util.Arrays.copyOfRangeByte:3863` | 4 | 11.43% |
| `java.lang.AbstractStringBuilder.<init>:124` | 3 | 8.57% |
| `java.lang.StringUTF16.compress:161` | 2 | 5.71% |
| `java.nio.HeapByteBuffer.<init>:71` | 1 | 2.86% |

## read-after-growth

JFR: `jfr-read-after-growth.jfr`, событий `jdk.ObjectAllocationSample`: **8880**, сумма весов сэмплов: **170.99 ГБ**. Это не объём аллокаций: JFR приписывает сэмплу вес TLAB, поэтому сумма весов и доли по весу могут быть завышены в десятки раз. Для объёма используйте GC-лог, для структуры — количество сэмплов.

### Классы: выборка и вес

| Класс | Сэмплов | Доля сэмплов | Доля веса |
|---|---:|---:|---:|
| `[Ljava.lang.Object;` | 1335 | 15.03% | 7.72% |
| `[B` | 494 | 5.56% | 8.13% |
| `java.util.HashMap$Node` | 489 | 5.51% | 4.80% |
| `org.hibernate.engine.internal.EntityEntryImpl` | 388 | 4.37% | 4.49% |
| `com.example.Parser.model.Vacancy` | 345 | 3.89% | 4.11% |
| `org.hibernate.engine.internal.StatefulPersistenceContext$EntityHolderImpl` | 338 | 3.81% | 1.21% |
| `[Ljava.util.HashMap$Node;` | 337 | 3.80% | 4.47% |
| `org.hibernate.engine.internal.EntityEntryContext$ManagedEntityImpl` | 241 | 2.71% | 1.04% |
| `org.hibernate.engine.spi.EntityKey` | 193 | 2.17% | 0.88% |
| `java.util.HashMap` | 179 | 2.02% | 0.65% |

### Где аллоцируется `byte[]` (494 сэмплов)

| Стек (верхний кадр) | Сэмплов | Доля `byte[]` |
|---|---:|---:|
| `jdk.internal.misc.Unsafe.allocateUninitializedArray:1380` | 229 | 46.36% |
| `java.util.Arrays.copyOfRangeByte:3863` | 76 | 15.38% |
| `java.util.Arrays.copyOf:3541` | 71 | 14.37% |
| `java.nio.HeapByteBuffer.<init>:71` | 28 | 5.67% |
| `java.lang.StringUTF16.compress:161` | 24 | 4.86% |
| `java.lang.AbstractStringBuilder.<init>:101` | 20 | 4.05% |
| `java.lang.AbstractStringBuilder.<init>:124` | 20 | 4.05% |
| `java.lang.Integer.toString:458` | 11 | 2.23% |
| `java.lang.StringLatin1.toLowerCase:436` | 9 | 1.82% |
| `io.micrometer.core.instrument.observation.DefaultMeterObservationHandler.onStart:74` | 3 | 0.61% |

