`com/sun/jna/Structure.java` from JNA 5.18.1 (Apache-2.0 / LGPL-2.1, https://github.com/java-native-access/jna),
with its four `computeIfAbsent(..., lambda)` calls rewritten as plain get/put. Android has no LambdaMetafactory and
this build's dx can't desugar lambdas, so the class is recompiled from source and replaces the one in jna-5.18.1.aar.
