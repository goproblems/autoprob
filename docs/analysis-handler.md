# Analysis Handler

`cmd=analysishandler` runs a worker for the GoProblems analysis queue.
Each process needs its own Analysis Client. The Client controls which tasks
the worker can accept.

## Create a Client

1. Sign in to GoProblems with your administrator account and open
   **Admin → Resources → Analysis Clients → Add new**.
2. Enter a name, check **Is Enabled** and select the allowed task types.
   For a general-purpose worker, you can select all task types.
3. Enter `b18c384nbt-humanv0.bin.gz` in **Human model**.
4. Save the Client and note the **Client ID**.

## Configure the worker

1. In the same GoProblems environment, open **Settings → API Access** (`/settings/token`).
   Enable API access if needed and copy your API token. Keep it private.
2. In the repository root, make a copy of [analysis-worker.example.properties](../analysis-worker.example.properties)
   for each environment you use. For example, add `.staging` or `.production`
   before `.properties`.

   | Environment | Suggested filename                          | Connection setting                       |
   | ----------- | ------------------------------------------- | ---------------------------------------- |
   | Staging     | `analysis-worker-tf3.staging.properties`    | `baseurl=https://staging.goproblems.com` |
   | Production  | `analysis-worker-tf3.production.properties` | `baseurl=https://goproblems.com`         |

3. Set the URL, API token and local paths. Enter the **Client ID** from the previous section in `clientId`.

   ```properties
   cmd=analysishandler
   baseurl=<GoProblems URL>
   apikey=<your API token>
   clientId=<Client ID>
   katago=<path to the KataGo executable>
   kata.config=config/analysis_worker.cfg
   kata.models.dir=<path to the models directory>
   ```

   Enter the paths to your local KataGo executable and models directory as shown below.

   ```properties
   katago=C:/KataGo/katago.exe
   kata.models.dir=C:/KataGo/models
   ```

4. Download both required models to `kata.models.dir` and keep their original filenames.

   - [kata1-tf3-b11c768-s11003M-d5973M-7gres.bin.gz](https://media.katagotraining.org/uploaded/networks/models/kata1/kata1-tf3-b11c768-s11003M-d5973M-7gres.bin.gz) is our current default analysis model.
   - KataGo loads [b18c384nbt-humanv0.bin.gz](https://github.com/lightvector/KataGo/releases/download/v1.15.0/b18c384nbt-humanv0.bin.gz) alongside the analysis model to predict human moves.

We recommend using one primary analysis model per worker. Switching primary
models delays the next task while KataGo restarts and loads the new weights.

The worker reports the host name and resource usage by default. To opt out,
set `analysis.telemetry.enabled=false` in the local file.

## Start the worker

**macOS and Linux**

```sh
mvn compile dependency:copy-dependencies && java -cp 'target/classes:target/dependency/*' autoprob.GoTool analysis-worker-tf3.staging.properties
```

**Windows**

```bat
mvn compile dependency:copy-dependencies && java -cp "target/classes;target/dependency/*" autoprob.GoTool analysis-worker-tf3.staging.properties
```

For production, replace the filename with `analysis-worker-tf3.production.properties`.

When you see `Applied Client configuration revision` in the console, the worker is ready to accept tasks.

You can also check the Analysis Clients page for [staging](https://staging.goproblems.com/analysis-clients)
or [production](https://goproblems.com/analysis-clients) to see if your Client is **Online**.

## Troubleshooting

| Symptom                      | Check                                                                                                                      |
| ---------------------------- | -------------------------------------------------------------------------------------------------------------------------- |
| HTTP 401 or 403              | Check API access, the administrator role and **Is Enabled**.                                                               |
| HTTP 404 during registration | Check that the Client ID belongs to the environment in `baseurl`.                                                          |
| Client ID already in use     | Stop the other instance or assign a separate Client ID.                                                                    |
| Applied but idle             | Check the allowed task types, target Client IDs and available GPU slots. Live analysis also requires a Mercure connection. |
| HTTP 426                     | Update autoprob and rebuild before restarting the worker.                                                                  |
