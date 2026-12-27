# When a Staging Functions deployment only partly succeeds

This guide is for an already approved deployment to **`bikepart-staging-97`**.
Follow the [Connected Staging preflight](connected-staging.md#2-verify-the-backend-before-any-cloud-deployment)
first. Do not use this guide to deploy to Production or change billing,
permissions, Firestore data, or the shop's setup.

## Read the deploy output before retrying

- **`Permission denied while using the Eventarc Service Agent` on first use:**
  Eventarc delivers Firestore changes to the Functions. Its permissions can
  take a few minutes to become available. Wait about seven minutes, then
  retry the same approved command once. If the same error returns, stop.
  Ask the Staging project administrator to verify the Eventarc service agent
  and its role in Staging. Do not grant broad roles or retry a different
  trigger error as if it were this one.
- **Container-image cleanup prompt:** This is separate from trigger creation.
  A one-day policy is Firebase CLI's default for deployment images; follow
  the project's approved retention policy if it differs. These are stored
  build images, not shop data or the copies used by running Functions.
  **Configured cleanup policy** does not mean the Functions deployed.
- **Mixed results:** One Function can succeed while others fail. Wait for
  **Deploy complete!**, then check the Function list. A working scheduled
  reconciliation Function alone does not prove the product-edit trigger works.

From the repository root, the Staging-only command for that approved retry
and the separate, read-only list check are:

```sh
firebase deploy --only functions:live-sync --project bikepart-staging-97
firebase functions:list --project bikepart-staging-97
```

The deploy selects the whole `live-sync` codebase in [firebase.json](../../firebase.json),
not just one Function. Run the list command only after the deploy command
finishes. If asked to delete an existing Function, decline and investigate.
If listing fails, status is unknown; do not treat it as an empty list.

Compare the list in `asia-south2` with the checked-in
[Function exports](../../functions/src/index.mjs). A successful deployment is
not yet a sync pass: use the [Connected Staging runbook](connected-staging.md)
to verify a sample edit with authorized test devices.

References: [Google Cloud's Eventarc troubleshooting](https://docs.cloud.google.com/eventarc/docs/troubleshooting)
and [Firebase's deployment-image cleanup guidance](https://firebase.google.com/docs/functions/manage-functions?gen=2nd#clean_up_deployment_artifacts).
