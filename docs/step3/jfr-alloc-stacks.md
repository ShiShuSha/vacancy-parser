# JFR: аллокации по классам и стекам

Источник — события `jdk.ObjectAllocationSample` из JFR-записей Шага 3. Сэмплы считаются по количеству событий; вес — по полю `weight`, которое JFR оценивает через TLAB. Если редкий класс получает огромный вес, это обычно значит, что он попал на границу TLAB, а не что он действительно съел столько памяти.

## parse-burst

JFR: `jfr-parse-burst.jfr`, событий `jdk.ObjectAllocationSample`: **1706**, сумма весов сэмплов: **0.60 ГБ**. Это не объём аллокаций: JFR приписывает сэмплу вес TLAB, поэтому сумма весов и доли по весу могут быть завышены в десятки раз. Для объёма используйте GC-лог, для структуры — количество сэмплов.

### Классы: выборка и вес

| Класс | Сэмплов | Доля сэмплов | Доля веса |
|---|---:|---:|---:|
| `[B` | 492 | 28.84% | 15.04% |
| `java.util.concurrent.locks.AbstractQueuedSynchronizer$ConditionNode` | 111 | 6.51% | 0.05% |
| `[Ljava.lang.Object;` | 86 | 5.04% | 2.39% |
| `java.lang.String` | 67 | 3.93% | 1.50% |
| `java.time.Instant` | 63 | 3.69% | 12.78% |
| `io.netty.channel.DefaultChannelPromise` | 57 | 3.34% | 6.82% |
| `java.util.ArrayList` | 32 | 1.88% | 0.87% |
| `[I` | 30 | 1.76% | 1.60% |
| `java.util.ArrayList$Itr` | 30 | 1.76% | 0.87% |
| `java.util.stream.FindOps$FindSink$OfRef` | 29 | 1.70% | 0.10% |

### Где аллоцируется `byte[]` (492 сэмплов)

| Стек (верхний кадр) | Сэмплов | Доля `byte[]` |
|---|---:|---:|
| `java.nio.HeapByteBuffer.<init>:71` | 123 | 25.00% |
| `io.netty.util.internal.PlatformDependent.allocateUninitializedArray:396` | 73 | 14.84% |
| `java.util.Arrays.copyOfRangeByte:3863` | 58 | 11.79% |
| `java.util.Arrays.copyOf:3541` | 58 | 11.79% |
| `java.lang.AbstractStringBuilder.<init>:101` | 29 | 5.89% |
| `java.lang.StringUTF16.newBytesFor:53` | 23 | 4.67% |
| `java.lang.String.<init>:545` | 21 | 4.27% |
| `java.lang.String.encodeUTF8_UTF16:1326` | 19 | 3.86% |
| `java.lang.String.<init>:4776` | 17 | 3.46% |
| `jdk.internal.misc.Unsafe.allocateUninitializedArray:1380` | 15 | 3.05% |

## parse-load

JFR: `jfr-parse-load.jfr`, событий `jdk.ObjectAllocationSample`: **4560**, сумма весов сэмплов: **111.48 ГБ**. Это не объём аллокаций: JFR приписывает сэмплу вес TLAB, поэтому сумма весов и доли по весу могут быть завышены в десятки раз. Для объёма используйте GC-лог, для структуры — количество сэмплов.

### Классы: выборка и вес

| Класс | Сэмплов | Доля сэмплов | Доля веса |
|---|---:|---:|---:|
| `[B` | 1376 | 30.18% | 1.39% |
| `[Ljava.lang.Object;` | 370 | 8.11% | 0.24% |
| `java.lang.String` | 120 | 2.63% | 0.10% |
| `java.util.ArrayList` | 107 | 2.35% | 0.11% |
| `java.util.concurrent.ConcurrentHashMap$Node` | 95 | 2.08% | 0.03% |
| `java.time.Instant` | 80 | 1.75% | 94.78% |
| `[Ljava.util.HashMap$Node;` | 76 | 1.67% | 0.04% |
| `[I` | 71 | 1.56% | 0.23% |
| `java.util.concurrent.locks.AbstractQueuedSynchronizer$ConditionNode` | 67 | 1.47% | 0.00% |
| `java.nio.HeapCharBuffer` | 64 | 1.40% | 0.01% |

### Где аллоцируется `byte[]` (1376 сэмплов)

| Стек (верхний кадр) | Сэмплов | Доля `byte[]` |
|---|---:|---:|
| `java.util.Arrays.copyOf:3541` | 403 | 29.29% |
| `java.lang.String.<init>:577` | 213 | 15.48% |
| `java.util.Arrays.copyOfRangeByte:3863` | 171 | 12.43% |
| `java.nio.HeapByteBuffer.<init>:71` | 149 | 10.83% |
| `java.lang.AbstractStringBuilder.<init>:101` | 89 | 6.47% |
| `java.lang.StringUTF16.newBytesFor:53` | 58 | 4.22% |
| `java.lang.String.encodeUTF8_UTF16:1326` | 55 | 4.00% |
| `java.lang.String.<init>:545` | 52 | 3.78% |
| `io.netty.util.internal.PlatformDependent.allocateUninitializedArray:396` | 46 | 3.34% |
| `java.lang.StringUTF16.compress:161` | 32 | 2.33% |

## read-before-growth

JFR: `jfr-read-before-growth.jfr`, событий `jdk.ObjectAllocationSample`: **8861**, сумма весов сэмплов: **107.86 ГБ**. Это не объём аллокаций: JFR приписывает сэмплу вес TLAB, поэтому сумма весов и доли по весу могут быть завышены в десятки раз. Для объёма используйте GC-лог, для структуры — количество сэмплов.

### Классы: выборка и вес

| Класс | Сэмплов | Доля сэмплов | Доля веса |
|---|---:|---:|---:|
| `[Ljava.lang.Object;` | 2178 | 24.58% | 25.27% |
| `java.util.stream.Nodes$CollectorTask` | 747 | 8.43% | 1.40% |
| `org.hibernate.engine.internal.EntityEntryImpl` | 719 | 8.11% | 13.33% |
| `org.hibernate.engine.internal.StatefulPersistenceContext$EntityHolderImpl` | 592 | 6.68% | 10.89% |
| `com.example.Parser.model.Vacancy` | 559 | 6.31% | 9.70% |
| `[J` | 423 | 4.77% | 0.67% |
| `java.util.stream.Nodes$ToArrayTask$OfRef` | 417 | 4.71% | 0.47% |
| `org.hibernate.engine.internal.EntityEntryContext$ManagedEntityImpl` | 402 | 4.54% | 7.27% |
| `java.util.HashMap$Node` | 376 | 4.24% | 6.96% |
| `org.hibernate.engine.spi.EntityKey` | 334 | 3.77% | 5.94% |

### Где аллоцируется `byte[]` (100 сэмплов)

| Стек (верхний кадр) | Сэмплов | Доля `byte[]` |
|---|---:|---:|
| `java.nio.HeapByteBuffer.<init>:71` | 75 | 75.00% |
| `jdk.internal.misc.Unsafe.allocateUninitializedArray:1380` | 11 | 11.00% |
| `java.util.Arrays.copyOfRangeByte:3863` | 7 | 7.00% |
| `java.lang.AbstractStringBuilder.<init>:124` | 4 | 4.00% |
| `java.util.Arrays.copyOf:3541` | 3 | 3.00% |

## read-after-growth

JFR: `jfr-read-after-growth.jfr`, событий `jdk.ObjectAllocationSample`: **8398**, сумма весов сэмплов: **135.47 ГБ**. Это не объём аллокаций: JFR приписывает сэмплу вес TLAB, поэтому сумма весов и доли по весу могут быть завышены в десятки раз. Для объёма используйте GC-лог, для структуры — количество сэмплов.

### Классы: выборка и вес

| Класс | Сэмплов | Доля сэмплов | Доля веса |
|---|---:|---:|---:|
| `[Ljava.lang.Object;` | 2800 | 33.34% | 39.66% |
| `org.hibernate.engine.internal.EntityEntryImpl` | 1100 | 13.10% | 16.76% |
| `com.example.Parser.model.Vacancy` | 971 | 11.56% | 16.58% |
| `org.hibernate.engine.internal.StatefulPersistenceContext$EntityHolderImpl` | 937 | 11.16% | 16.06% |
| `org.hibernate.engine.internal.EntityEntryContext$ManagedEntityImpl` | 634 | 7.55% | 1.38% |
| `org.hibernate.engine.spi.EntityKey` | 529 | 6.30% | 1.19% |
| `java.util.HashMap$Node` | 355 | 4.23% | 1.03% |
| `[Ljava.util.HashMap$Node;` | 345 | 4.11% | 1.16% |
| `java.lang.Long` | 294 | 3.50% | 0.81% |
| `java.util.ArrayList$ArrayListSpliterator` | 51 | 0.61% | 0.93% |

### Где аллоцируется `byte[]` (23 сэмплов)

| Стек (верхний кадр) | Сэмплов | Доля `byte[]` |
|---|---:|---:|
| `java.nio.HeapByteBuffer.<init>:71` | 7 | 30.43% |
| `java.util.Arrays.copyOfRangeByte:3863` | 5 | 21.74% |
| `java.lang.AbstractStringBuilder.<init>:101` | 5 | 21.74% |
| `(без стека)` | 2 | 8.70% |
| `java.util.Arrays.copyOf:3541` | 2 | 8.70% |
| `java.lang.StringUTF16.compress:161` | 1 | 4.35% |
| `java.util.Arrays.copyOfRange:3856` | 1 | 4.35% |
