# Fresh-phone setup

Room is the only source for screen reads. The Debug offline demo cannot
establish membership or authority. See the [setup guide](../../sync/fresh-phone-setup.md).

1. `ShopViewModel.refreshPhoneSetup` and `VerifiedShopReader` validate the account,
   shop grant, dataset and generation. Matching copies can reopen with verified
   local evidence; denied/missing server evidence cannot establish a matching
   grant. Different data with unsynced work blocks replacement.
2. `PhoneSetupDownloader` and `PrimaryFreshSetupProjection` stage bounded catalog,
   verified stock and permitted history pages with durable stage identity/cursors.
   Staff need not receive other cashiers' private receipts to see verified stock.
   Retry resumes rather than replacing the active database or replaying sales.
3. `RestoreActivation` checks the target is untouched and the staged data matches;
   a single recoverable activation journal switches the whole database. Setup
   does not grant primary or backup writer status. Activation uses separate
   verified local proof and enrolled installation key.

The exact local account/role/permission/dataset/epoch proof permits a cold offline
workspace only for that grant. Same-grant background recheck does not interrupt
permitted local editing; access pending is not offline checkout authority.
Revoke or changed identity invalidates the evidence. Never clone it from backup.

Regression: `PrimaryFreshSetupProjectionTest`, `PrimaryFreshSetupActivationTest`,
`PrimarySetupCatalogScaleTest`, `PhoneSetupActivationTest`,
`WorkspaceProofDeviceTest`, and `ShopNavigationAccessRecheckTest`.
