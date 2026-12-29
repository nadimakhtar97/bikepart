# Stock-only staff can register their own device

A stock worker may receive deliveries or count inventory without checkout
access. They still need to prove their own phone identity when submitting
an inventory request. Registration now permits existing edit-products,
receive-stock or correct-stock permissions in addition to checkout. A
read-only or pending member cannot register. Admin selection and primary
activation still require checkout permission, so enrollment cannot grant a
new role or make a stock-only phone the primary counter.

Sync Status shows registration for eligible stock-only staff, but never
shows primary selection or activation to them. No stock change or hosted
runtime activation occurs through this change.

Verified stock-only enrollment was denied before the change; 229 Functions
unit tests, real local authenticated callable, 104 rules/regressions, 64
Android API37 tests and 159 JVM tests now pass. Build/lint and Room v1
policy pass. No hosted activation, deployment or merge.
