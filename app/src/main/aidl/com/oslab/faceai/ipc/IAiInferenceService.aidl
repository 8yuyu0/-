package com.oslab.faceai.ipc;

import com.oslab.faceai.ipc.InferenceRequestParcel;
import com.oslab.faceai.ipc.InferenceResultParcel;
import com.oslab.faceai.ipc.ServiceStatusParcel;

/**
 * Binder AIDL IPC contract between the main UI/Camera process (com.oslab.faceai)
 * and the isolated AI Inference Service process (com.oslab.faceai:ai_inference).
 */
interface IAiInferenceService {
    InferenceResultParcel runPipeline(in InferenceRequestParcel request);
    ServiceStatusParcel getServiceStatus();
    void configureRuntime(int inferenceThreads, boolean runRecogOnSpoof);
    void triggerSimulatedCrash();
}
